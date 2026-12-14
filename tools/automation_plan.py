"""红石与分类机对照。坐标、供电时刻和验收条件由原版和地区服共用。"""
from collections import defaultdict


def fixture(start_x, start_z, *, wait_when_blocked=False):
    actions = defaultdict(list)

    def add(t, kind, x, y, z, value):
        assert 0 <= x < 80 and 0 <= z < 64
        actions[t].append((kind, f"{x + start_x} {y} {z + start_z}", value))

    def put(x, y, z, block, t=0):
        add(t, "put", x, y, z, block)

    def check(t, x, y, z, block):
        add(t, "block", x, y, z, block)

    def dust(x, y, z):
        put(x, y - 1, z, "stone")
        put(x, y, z, "redstone_wire")

    def seed(t, x, y, z, slot, item, count):
        add(t, "seed", x, y, z, f"{slot} {item} {count}")

    def slot(t, x, y, z, index, item, count):
        add(t, "slot", x, y, z, f"{index} {item} {count}")

    # 四个朝向，分别只通电一刻和持续通电。短脉冲应把方块留在外面。
    for z, duration in ((5, 1), (14, 10)):
        for x, facing, dx, dz in ((14, "east", 1, 0), (33, "west", -1, 0),
                                   (46, "south", 0, 1), (62, "north", 0, -1)):
            put(x, 80, z, f"sticky_piston[facing={facing}]")
            put(x + dx, 80, z + dz, "iron_block")
            put(x - dx, 80, z - dz, "redstone_block", 10)
            put(x - dx, 80, z - dz, "air", 10 + duration)
            check(30, x, 80, z, "sticky_piston[extended=false]")
            check(30, x + dx, 80, z + dz, "air" if duration == 1 else "iron_block")
            check(30, x + 2 * dx, 80, z + 2 * dz, "iron_block" if duration == 1 else "air")

    # 两条方向相反的线，立刻核对信号从 15 衰减到 0 以及断电后清空。
    for x, dx in ((5, 1), (42, -1)):
        for d in range(1, 17):
            dust(x + d * dx, 80, 20)
        for t in (10, 24, 50, 68):
            on = t in (10, 50)
            put(x, 80, 20, "redstone_block" if on else "air", t)
            for d in range(1, 17):
                power = max(16 - d, 0) if on else 0
                check(t, x + d * dx, 80, 20, f"redstone_wire[power={power}]")

    # 侦测器两次触发，第二次在首个脉冲内重复更新。中继器的四档延迟分开观察。
    put(15, 80, 25, "observer[facing=east]")
    dust(14, 80, 25)
    for t in (16, 46):
        put(16, 80, 25, "stone" if t == 16 else "glass", t)
        if t == 46:
            put(16, 80, 25, "dirt", t + 1)
        for offset in range(1, 9):
            on = 2 <= offset <= 3
            check(t + offset, 15, 80, 25, f"observer[powered={str(on).lower()}]")
            check(t + offset, 14, 80, 25, "redstone_wire[power=" + ("15" if on else "0") + "]")
    for delay in range(1, 5):
        x = delay * 8 + 23
        put(x, 79, 25, "stone")
        put(x, 80, 25, f"repeater[facing=east,delay={delay}]")
        dust(x - 1, 80, 25)
        for t, powered in ((16, True), (46, False)):
            put(x + 1, 80, 25, "redstone_block" if powered else "air", t)
            for offset in range(1, 12):
                on = powered == (offset >= delay * 2)
                check(t + offset, x, 80, 25, f"repeater[powered={str(on).lower()}]")
                check(t + offset, x - 1, 80, 25, "redstone_wire[power=" + ("15" if on else "0") + "]")

    # 主输入 15，侧输入由带有 45 或 46 件物品的五格容器提供，跨过强度 2/3 分界。
    for x, mode in ((15, "compare"), (31, "subtract")):
        put(x, 79, 31, "stone")
        put(x, 80, 31, f"comparator[facing=east,mode={mode}]")
        dust(x - 1, 80, 31)
        put(x + 1, 80, 31, "redstone_block")
        put(x, 79, 32, "stone")
        put(x, 80, 32, "comparator[facing=south]")
        put(x, 80, 33, "hopper[facing=east]")
        for t, count, signal in ((8, 45, 2), (28, 46, 3), (48, 45, 2)):
            seed(t, x, 80, 33, 0, "diamond", count)
            put(x - 1, 80, 32, "stone" if count == 45 else "glass", t)
            check(t + 9, x - 1, 80, 31, f"redstone_wire[power={15 if mode == 'compare' else 15 - signal}]")
        put(x + 1, 80, 31, "air", 62)
        check(70, x - 1, 80, 31, "redstone_wire[power=0]")

    # 真正的 41+1+1+1+1 分类单元。比较器经三格粉、中继器和火把自动解锁下方漏斗。
    for x in (14, 30, 46, 62):
        z = 40
        put(x, 78, z, "barrel")
        put(x + 2, 78, z, "stone")
        put(x + 1, 78, z, "redstone_wall_torch[facing=west]")
        put(x + 3, 77, z, "stone")
        put(x + 3, 78, z, "repeater[facing=east]")
        put(x + 1, 79, z, "stone")
        put(x, 79, z, "hopper")
        put(x, 80, z, "hopper[facing=west]")
        put(x + 1, 80, z, "comparator[facing=west]")
        dust(x + 2, 80, z)
        dust(x + 3, 80, z)
        dust(x + 4, 79, z)
        put(x, 81, z, "barrel")
        seed(3, x, 80, z, 0, "diamond", 41)
        for s in range(1, 5):
            seed(3, x, 80, z, s, "stick", 1)
        put(x + 1, 80, z + 1, "glass", 4)
        check(18, x, 79, z, "hopper[enabled=false]")
        check(18, x + 2, 80, z, "redstone_wire[power=2]")
        seed(20, x, 81, z, 0, "dirt", 7)
        seed(20, x, 81, z, 1, "diamond", 6)
        for t in (120, 160):
            check(t, x, 79, z, "hopper[enabled=false]")
            check(t, x + 2, 80, z, "redstone_wire[power=2]")
            # 比较器降回强度 2 后火把再次锁住下层漏斗。原版保留最后一颗。
            slot(t, x, 78, z, 0, "diamond", 5)
            slot(t, x, 79, z, 0, "diamond", 1)
            slot(t, x, 80, z, 0, "diamond", 41)
            for s in range(1, 5):
                slot(t, x, 80, z, s, "stick", 1)
            slot(t, x, 81, z, 0, "dirt", 7)
            slot(t, x, 81, z, 1, "air", 0)

    # 前面只有不兼容的半满格。两刻后让出一个可堆叠的格子，核对恢复时机和第二次搬运。
    for x, direction in ((15, "push"), (31, "pull")):
        z = 50
        if direction == "push":
            source = (x, 80, z)
            target = (x + 1, 80, z)
            put(*target, "barrel")
            put(*source, "hopper[facing=east]")
            size = 27
        else:
            source = (x, 81, z)
            target = (x, 80, z)
            put(*source, "barrel")
            put(*target, "hopper[facing=east]")
            size = 5
        for s in range(size):
            seed(6, *target, s, "stick", 1)
        seed(20, *source, 0, "diamond", 4)
        slot(22, *source, 0, "diamond", 4)
        seed(22, *target, 0, "diamond", 1)
        # 未搬成功时，原版下一刻再试。显式开启 Paper 旧选项时，从第 20 刻起等满 8 刻。
        first_observation = 29 if wait_when_blocked else 23
        for t in range(23, 55):
            moved = min(4, max(0, 1 + (t - first_observation) // 8))
            slot(t, *source, 0, "diamond" if moved < 4 else "air", 4 - moved)
            slot(t, *target, 0, "diamond", 1 + moved)
        for s in range(1, size):
            slot(54, *target, s, "stick", 1)
    return dict(sorted(actions.items()))


def order_fixture(start_x, start_z):
    """两台面对面的黏性活塞只留一个空位。两路一样长，靠最终占位记录先后。"""
    actions = defaultdict(list)
    for row, (dx, dz, forward, backward) in enumerate((
            (1, 0, "east", "west"), (0, 1, "south", "north"),
            (-1, 0, "west", "east"), (0, -1, "north", "south"))):
        for column in range(4):
            x = 12 + column * 15 + row
            z = 9 + row * 14 + column

            def add(t, kind, across, back, y, block):
                pos = f"{start_x + x + dx * across - dz * back} {y} {start_z + z + dz * across + dx * back}"
                actions[t].append((kind, pos, block))

            for i in range(-3, 4):
                add(0, "put", i, 3, 80, "stone")
                add(0, "put", i, 3, 81, "redstone_wire")
            for side, facing, block in ((-1, forward, "iron_block"), (1, backward, "gold_block")):
                for length in range(3):
                    add(0, "put", side * 3, length, 80, "obsidian")
                    add(0, "put", side * 3, length, 81, "redstone_wire")
                add(0, "put", side * 2, 0, 80, f"sticky_piston[facing={facing}]")
                add(0, "put", side, 0, 80, block)

            # 原版 26.3 在这 16 个具体位置的实测结果。换坐标或游戏版本都需重新对照。
            winner = "gold_block" if row == 1 else "iron_block"
            for tick in (10, 30, 50):
                add(tick, "put", 0, 4, 81, "redstone_block")
                for side in (-3, 3):
                    add(tick + 6, "block", side, 0, 81, "redstone_wire[power=9]")
                add(tick + 6, "block", 0, 0, 80, winner)
                first = 1 if winner == "gold_block" else -1
                add(tick + 6, "block", first, 0, 80, "piston_head[type=sticky]")
                add(tick + 6, "block", -first, 0, 80, "iron_block" if first == 1 else "gold_block")
                add(tick + 6, "block", -first * 2, 0, 80, "sticky_piston[extended=false]")
                add(tick + 10, "put", 0, 4, 81, "air")
                add(tick + 17, "block", 0, 0, 80, "air")
                add(tick + 17, "block", -1, 0, 80, "iron_block")
                add(tick + 17, "block", 1, 0, 80, "gold_block")
    return dict(sorted(actions.items()))
