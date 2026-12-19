package cn.hotcoco.cocoheart.protection;

import ca.spottedleaf.moonrise.common.util.TickThread;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;

/** 记录仍在等插件答复的开窗。玩家离开地区前就撤回查看关系，回调结束后不能再装回旧菜单。 */
public final class WindowOpening implements AutoCloseable {
    private final ServerPlayer player;
    private final AbstractContainerMenu opening;
    private final WindowOpening outer;
    private AbstractContainerMenu prior;
    private boolean departed;

    public WindowOpening(ServerPlayer player, AbstractContainerMenu opening) {
        this.player = player;
        this.opening = opening;
        this.outer = player.cocoheart$opening;
        player.cocoheart$opening = this;
    }

    public static boolean present(ServerPlayer player) {
        return TickThread.isTickThreadFor(player) && !player.isRemoved();
    }

    /** 先保留原来窗口的身份，正常的事件取消仍由原来的回调处理。 */
    public void transfer() {
        prior = player.containerMenu;
        prior.transferTo(opening, player.getBukkitEntity());
    }

    public boolean departed() {
        return departed;
    }

    public static void leave(ServerPlayer player) {
        var current = player.cocoheart$opening;
        player.cocoheart$opening = null;
        while (current != null) {
            current.departed = true;
            if (current.prior != null) {
                current.opening.transferTo(current.prior, player.getBukkitEntity());
            }
            current = current.outer;
        }
    }

    @Override
    public void close() {
        // 离开后玩家可能已经在另一地区开新窗口，原线程不能再访问其状态。
        if (!departed) player.cocoheart$opening = outer;
    }
}
