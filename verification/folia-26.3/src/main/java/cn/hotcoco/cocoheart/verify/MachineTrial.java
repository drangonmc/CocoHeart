package cn.hotcoco.cocoheart.verify;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 读取原版对照使用的同一张操作表，不从其他地区读写方块。 */
public final class MachineTrial extends JavaPlugin {
    private final Map<Integer, List<String>> plan = new HashMap<>();
    private final Map<String, Integer> failedChecks = new LinkedHashMap<>();
    private final List<String> failedSamples = new ArrayList<>();
    private ServerLevel level;
    private String scenario;
    private int last;
    private int step;
    private int checked;
    private int expected;
    private int failures;
    private int elapsed;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        scenario = System.getProperty("cocoheart.regionTrial", "");
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !List.of("machine", "automation", "order").contains(scenario)
                || !world.getName().equals("cocoheart_trial_" + scenario)) {
            throw new IllegalStateException("expected isolated machine trial");
        }
        level = ((CraftWorld) world).getHandle();
        if (scenario.equals("automation")) {
            getLogger().info("WORLD_TRIAL hopperWait=" + level.paperConfig().hopper.cooldownWhenFull);
        }
        try (var reader = new BufferedReader(new InputStreamReader(getResource("machine.txt"), StandardCharsets.UTF_8))) {
            expected = Integer.parseInt(reader.readLine());
            for (String line : reader.lines().toList()) {
                int tick = Integer.parseInt(line.substring(0, line.indexOf(' ')));
                plan.computeIfAbsent(tick, k -> new ArrayList<>()).add(line);
                last = Math.max(last, tick);
            }
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> {
            for (int x = 24; x <= 28; x++) {
                for (int z = 96; z <= 99; z++) {
                    world.setChunkForceLoaded(x, z, true);
                }
            }
            Bukkit.getRegionScheduler().runAtFixedRate(this, world, 26, 98, task -> {
                // 区块归这个地区负责，并不表示该区块已开始处理方块更新。
                int active = activeChunks(world);
                if (step == 0) {
                    elapsed++;
                    if (elapsed == 1 || elapsed == 40) {
                        getLogger().info("WORLD_TRIAL warmup=" + elapsed + " active=" + active);
                    }
                    if (elapsed > 400) throw new IllegalStateException("machine chunks not ticking");
                    if (elapsed < 40 || active != 20) return;
                    getLogger().info("WORLD_TRIAL start=" + elapsed + " active=" + active);
                } else if (active != 20) {
                    // 运行中途停止更新不能靠暂停计时跳过。
                    throw new IllegalStateException("machine lost active chunks at step " + step);
                }
                for (String action : plan.getOrDefault(step, List.of())) {
                    if (!execute(action)) {
                        failures++;
                        var fields = action.split(" ");
                        String key = step + " " + fields[1];
                        failedChecks.merge(key, 1, Integer::sum);
                        if (failedSamples.size() < 32) {
                            var pos = new BlockPos(Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4]));
                            var actual = fields[1].equals("slot") || fields[1].equals("empty")
                                    ? ((Container) level.getBlockEntity(pos)).getItem(fields[1].equals("empty") ? 0 : Integer.parseInt(fields[5])).toString()
                                    : level.getBlockState(pos).toString();
                            failedSamples.add(action + " actual=" + actual);
                        }
                    }
                }
                if (step++ == last) {
                    task.cancel();
                    boolean passed = expected > 0 && checked == expected && failures == 0;
                    for (var entry : failedChecks.entrySet()) {
                        getLogger().info("WORLD_TRIAL_FAILED_GROUP " + entry.getKey() + " count=" + entry.getValue());
                    }
                    for (String sample : failedSamples) {
                        getLogger().info("WORLD_TRIAL_FAILED_SAMPLE " + sample);
                    }
                    getLogger().info("WORLD_TRIAL_DONE " + scenario + " " + (passed ? "PASS" : "FAIL")
                            + " checked=" + checked + " failures=" + failures);
                }
            }, 1, 1);
        }, 3);
    }

    private int activeChunks(org.bukkit.World world) {
        int count = 0;
        for (int x = 24; x <= 28; x++) {
            for (int z = 96; z <= 99; z++) {
                if (Bukkit.isOwnedByCurrentRegion(world, x, z) && level.isPositionTickingWithEntitiesLoaded(
                        net.minecraft.world.level.ChunkPos.pack(x, z))) count++;
            }
        }
        return count;
    }

    private boolean execute(String action) {
        var fields = action.split(" ");
        if (!fields[1].equals("put") && !fields[1].equals("seed")) checked++;
        return executeAt(level, action, fields);
    }

    static boolean executeAt(ServerLevel level, String action, String[] fields) {
        var pos = new BlockPos(Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4]));
        if (!Bukkit.isOwnedByCurrentRegion(level.getWorld(), pos.getX() >> 4, pos.getZ() >> 4)) {
            throw new IllegalStateException("machine spans unrelated regions");
        }
        if (fields[1].equals("put") || fields[1].equals("block")) {
            try {
                var parsed = BlockStateParser.parseForBlock(level.registryAccess().lookupOrThrow(Registries.BLOCK), fields[5], false);
                if (fields[1].equals("put")) {
                    level.setBlockAndUpdate(pos, parsed.blockState());
                    return true;
                }
                BlockState actual = level.getBlockState(pos);
                if (!actual.is(parsed.blockState().getBlock())) {
                    return false;
                }
                for (Property<?> key : parsed.properties().keySet()) {
                    if (!actual.getValue(key).equals(parsed.properties().get(key))) {
                        return false;
                    }
                }
                return true;
            } catch (CommandSyntaxException error) {
                throw new IllegalArgumentException(action, error);
            }
        }
        var container = (Container) level.getBlockEntity(pos);
        switch (fields[1]) {
            case "seed" -> {
                var stack = item(fields[6]).getDefaultInstance();
                if (fields.length > 7) stack.setCount(Integer.parseInt(fields[7]));
                container.setItem(Integer.parseInt(fields[5]), stack);
                container.setChanged();
                return true;
            }
            case "slot" -> {
                var stack = container.getItem(Integer.parseInt(fields[5]));
                int count = Integer.parseInt(fields[7]);
                return count == 0 ? stack.isEmpty() : stack.is(item(fields[6])) && stack.getCount() == count;
            }
            case "result" -> {
                var result = container.getItem(0);
                for (int slot = 1; slot < container.getContainerSize(); slot++) {
                    if (!container.getItem(slot).isEmpty()) {
                        return false;
                    }
                }
                return fields[5].equals("green_dye") && result.is(Items.DYE.green())
                        && result.getCount() == 1;
            }
            case "empty" -> {
                return container.isEmpty();
            }
            default -> throw new IllegalArgumentException(action);
        }
    }

    private static net.minecraft.world.item.Item item(String name) {
        return switch (name) {
            case "cactus" -> Items.CACTUS;
            case "coal" -> Items.COAL;
            case "oak_planks" -> Items.OAK_PLANKS;
            case "diamond" -> Items.DIAMOND;
            case "green_dye" -> Items.DYE.green();
            case "stick" -> Items.STICK;
            case "dirt" -> Items.DIRT;
            default -> throw new IllegalArgumentException(name);
        };
    }
}
