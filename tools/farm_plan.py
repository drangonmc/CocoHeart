"""刷铁机和水冲刷怪塔。由原版与两个地区服读取同一张方块表。"""

X, Y, Z = 392, 100, 1544


def layout():
    blocks = {}

    def put(x, y, z, name):
        blocks[(X + x, Y + y, Z + z)] = name

    # 观察点距暗室 26 至 40 格。地面在玩家 128 格以外。
    put(0, -1, -10, "glass")
    # 村民室使用玻璃地板，床上方留足空间，僵尸被矮墙隔开。
    for x in range(-5, 2):
        for z in range(-3, 5):
            put(x, -1, z, "glass")
            if x in (-5, 1) or z in (-3, 4):
                put(x, 0, z, "glass")
                put(x, 1, z, "glass")
                put(x, 2, z, "glass")
            if z == 2:
                put(x, 0, z, "glass")
    for x in (-3, -2, -1):
        put(x, 0, -2, "red_bed[part=head,facing=north]")
        put(x, 0, -1, "red_bed[part=foot,facing=north]")
    # 只有屋顶留出铁傀儡高度。两格宽落井，脚边漏斗接入木桶。
    for z in range(-6, 7):
        for x in range(-7, 5):
            if x in (-7, 4) or abs(z) == 6:
                for y in range(-2, 7):
                    put(x, y, z, "glass")
            elif x < 2:
                put(x, 3, z, "stone")
            else:
                put(x, -4, z, "barrel")
                put(x, -3, z, "hopper[facing=down]")
                put(x, -2, z, "oak_fence_gate[open=true]")
                put(x, 4, z, "oak_fence_gate[open=true]")
        if abs(z) < 6:
            put(1, -1, z, "glass")
    for z in range(-5, 6):
        put(-6, 4, z, "water")
        for x in (2, 3):
            put(x, -1, z, "lava")
    # 全封闭暗室，冲水后从开着的栅栏门跌落，下方漏斗收集。
    for x in range(-9, 10):
        for z in range(16, 28):
            put(x, 3, z, "stone")
            put(x, 4, z, "stone_slab[type=bottom]")
            if x in (-9, 9) or z in (16, 27):
                for y in range(-2, 3):
                    put(x, y, z, "stone")
            elif z <= 24:
                put(x, -1, z, "stone")
            else:
                put(x, 0, z, "oak_fence_gate[open=true]")
                put(x, -31, z, "barrel")
                put(x, -30, z, "hopper[facing=down]")
                for y in range(-29, 0):
                    put(x, y, 24, "stone")
                    put(x, y, 27, "stone")
        if abs(x) == 9:
            for y in range(-29, 0):
                for z in (25, 26):
                    put(x, y, z, "stone")
    for x in range(-8, 9):
        put(x, 0, 16, "dispenser[facing=south]")
    return blocks


def attach(jar):
    jar.writestr("farm.txt", "".join(f"{x} {y} {z} {name}\n" for (x, y, z), name in layout().items()))
