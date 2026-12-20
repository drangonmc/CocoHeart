"""只读复盘一个 CocoHeart 长跑进程。只打印规定的数字、标识和分类，不打印原行。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
import time

COLUMNS = ("run pid jvmStartMs seq wallMs elapsedMs phase online joins quits kicks teleports opens "
           "regions missing slowId slowSamples p95Ns p99Ns maxNs interval95Ns interval99Ns intervalMaxNs intervalId "
           "scanNs queueMs heapBytes heapLimit "
           "directBytes threads openFiles cpuNs gcCount gcMs").split()
PHASES = ("idle", "city", "bases", "explore", "trade", "mixed", "recovery")
COUNTERS = ("joins", "quits", "kicks", "teleports", "opens", "cpuNs", "gcCount", "gcMs")
REGION_VALUES = {"slowId", "p95Ns", "p99Ns", "maxNs", "interval95Ns", "interval99Ns", "intervalMaxNs", "intervalId"}
OPTIONAL = REGION_VALUES | {"directBytes", "heapLimit", "openFiles", "cpuNs", "gcCount", "gcMs"}
DAY = 86_400_000
PERIOD = 10_000
GAP = 3 * PERIOD
MAX_SIZE = 256 * 1024 * 1024
HASH = re.compile("[0-9a-f]{64}")
RUN = re.compile("[0-9a-f]{32}")


class Invalid(ValueError):
    pass


def require(ok, message):
    if not ok:
        raise Invalid(message)


def regular(file, limit=MAX_SIZE):
    entry = file.lstat()
    require(stat.S_ISREG(entry.st_mode) and not linked(entry) and entry.st_size <= limit, "记录不是常规文件或超过读取上限")


def linked(entry):
    return stat.S_ISLNK(entry.st_mode) or getattr(entry, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT


def directory(folder):
    entry = folder.lstat()
    require(stat.S_ISDIR(entry.st_mode) and not linked(entry), "请指定单次试验的实际目录")


def digest(path):
    regular(path)
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "记录字段重复")
        result[key] = value
    return result


def metadata(file):
    regular(file, 65536)
    try:
        value = json.loads(file.read_bytes().decode("utf8"), object_pairs_hook=unique)
    except (ValueError, RecursionError):
        raise Invalid("起止记录格式错误") from None
    require(isinstance(value, dict), "起止记录内容错误")
    return value


def integer(row, name, minimum=0):
    value = row.get(name)
    require(type(value) is int and minimum <= value < 2**63, "数字字段缺失或越界")
    return value


def fingerprint(row, key):
    value = row.get(key)
    require(type(value) is str and HASH.fullmatch(value), "程序或记录指纹格式错误")
    return value


def check_begin(row, name):
    require(RUN.fullmatch(name) and row.get("run") == name, "请单独指定一次运行，不能拼接目录")
    require(integer(row, "format") == 1 and integer(row, "periodMs") == PERIOD, "不支持的记录版本或间隔")
    integer(row, "pid", 1)
    integer(row, "startedMs", 1)
    for key in ("program", "server", "recorder", "plugins", "settings"):
        fingerprint(row, key)
    require(row.get("platform") in ("Linux", "Windows", "Other"), "系统类别无效")
    require(row.get("mode") in ("online", "fixture"), "运行类型无效")
    for key in ("heapMiB", "pluginCount", "freeBytes"):
        integer(row, key)


def decode(line, begin):
    require(line.endswith(b"\n") and len(line) <= 2048, "行未写完或过长")
    parts = line[:-1].split(b"\t")
    require(len(parts) == len(COLUMNS), "采样列数错误")
    row = {}
    for key, raw in zip(COLUMNS, parts):
        if key in ("run", "phase"):
            row[key] = raw.decode("ascii")
        else:
            require(re.fullmatch(rb"0|[1-9][0-9]{0,18}|-1", raw), "采样字段无效")
            row[key] = int(raw)
            integer(row, key, -1 if key in OPTIONAL else 0)
    require(row["run"] == begin["run"] and row["pid"] == begin["pid"], "运行编号或进程已变化")
    require(row["phase"] in PHASES, "负载标记无效")
    require(row["threads"] > 0 and row["missing"] <= row["regions"], "线程数或地区数无效")
    if row["regions"] == row["missing"]:
        require(all(row[k] == -1 for k in REGION_VALUES)
                and not row["slowSamples"], "未测地区不能填入耗时")
    else:
        require(0 <= row["p95Ns"] <= row["p99Ns"] <= row["maxNs"] and row["slowSamples"] > 0
                and row["slowId"] >= 0 and row["intervalId"] >= 0
                and 0 <= row["interval95Ns"] <= row["interval99Ns"] <= row["intervalMaxNs"],
                "地区样本或分位不完整")
    return row


def maximum(data, key, sample):
    if sample >= 0:
        data[key] = max(data.get(key) or 0, sample)


def tier(duration):
    for days, label in ((15, "15 天"), (10, "10 天"), (1, "24 小时")):
        if duration >= days * DAY:
            return label
    return "短测"


def utc_now():
    return time.time_ns() // 1_000_000


def process_numbers(end):
    data = {key: integer(end, key) for key in (
        "saveErrors", "warnings", "errors", "exceptions", "timeouts", "freeBytes", "ready", "start", "saved")}
    data["exitCode"] = integer(end, "exitCode", -2**31)
    for key in ("shutdownMs", "saveMs"):
        data[key] = integer(end, key, -1)
    for key in ("invalidLists", "incomplete", "recorderErrors"):
        if key in end:
            data[key] = integer(end, key)
    return data


def incomplete(folder, error):
    """失败时从与本次开服相符的退出单中恢复数字，不读取或回显用户日志。"""
    reason = str(error) if isinstance(error, Invalid) else "记录缺失或无法读取"
    result = dict(error=reason, intact=False, finished=False, targetAccepted=False, durationTier="未确认", process={})
    try:
        directory(folder)
        require(RUN.fullmatch(folder.name), "无效场次")
        before = folder / "begin.json"
        begin = metadata(before)
        check_begin(begin, folder.name)
        end = metadata(folder / "exit.json")
        require(begin["run"] == end.get("run") and begin["pid"] == integer(end, "pid", 1)
                and digest(before) == fingerprint(end, "begin"), "未核对同场进程")
        numbers = process_numbers(end)
        result.update(finished=True, process=numbers, program=begin["program"], run=begin["run"])
        if not os.path.lexists(folder / "samples.tsv") and not numbers["start"]:
            result["error"] = "进程在记录器启用前结束，没有采样"
    except (OSError, Invalid):
        # 无法证明退出单来自该进程时，不认领退出码。
        result["processUnverified"] = True
    return result


def show_process(numbers):
    if not numbers:
        print("没有可与本次开服配对的退出码。")
        return
    print(f"退出码 {numbers['exitCode']}，保存异常 {numbers['saveErrors']} 行，"
          f"错误 {numbers['errors']} 行，警告 {numbers['warnings']} 行，心跳超时 {numbers['timeouts']} 行，"
          f"关服至退出 {compact(numbers['shutdownMs'], 1000)} 秒，其中保存段 {compact(numbers['saveMs'], 1000)} 秒。")
    if numbers["ready"] != 1:
        print("未确认开服完成。")
    if numbers["saved"] != 1 or numbers.get("incomplete"):
        print("未确认完整保存，停止自动重启并保留现场。")
    if numbers.get("invalidLists"):
        print("名单读取失败。保留原件，检查白名单、管理员和封禁名单，从已核实的同一批备份恢复。")
    if numbers.get("recorderErrors"):
        print("记录器报错，请检查写入权限、空间和记录文件。")


def continuity(previous, row):
    """数字与时间图共用相邻样本定义。序号断一次后，可以从本次样本重新开始累计。"""
    if previous is None:
        return 0, row["seq"] != 1, False
    gap = row["elapsedMs"] - previous["elapsedMs"]
    wall = row["wallMs"] - previous["wallMs"]
    return gap, row["seq"] != previous["seq"] + 1, wall <= 0 or abs(wall - gap) > 5000


class Run:
    def __init__(self, begin):
        self.begin = begin
        self.first = None
        self.last = None
        self.count = 0
        self.since200 = None
        self.span200 = 0
        self.at200 = 0
        self.max_gap = 0
        self.gaps = 0
        self.measured = 0
        self.peaks = {}
        self.slowest = {}
        self.longest = {}
        self.slow_windows = 0
        self.days = {}
        self.phases = {}
        self.alerts = []

    def warn(self, reason):
        if reason not in self.alerts:
            self.alerts.append(reason)

    def add(self, row):
        prev = self.last
        gap, lost, clock = continuity(prev, row)
        if lost:
            self.warn("采样序号中断或重复")
        if lost or clock or gap > GAP:
            self.since200 = None
        if prev is None:
            self.first = row
            require(self.begin["startedMs"] - 5000 <= row["jvmStartMs"] <= row["wallMs"] + 5000,
                    "虚拟机启动时间与本次试验不符")
            if row["elapsedMs"] > GAP:
                self.warn("启用后首份样本迟到")
        else:
            require(prev["jvmStartMs"] == row["jvmStartMs"], "虚拟机已重启")
            require(gap > 0, "单调计时倒退或重复")
            self.max_gap = max(gap, self.max_gap)
            if gap > GAP:
                self.gaps += 1
                self.warn("采样相隔超过 30 秒")
            if clock:
                self.warn("系统时钟跳变或机器休眠")
            for field in COUNTERS:
                if 0 <= row[field] < prev[field]:
                    self.warn("累计计数发生回退")
            if not lost and not clock and gap <= GAP and 0 <= prev["gcMs"] <= row["gcMs"]:
                maximum(self.peaks, "gcDeltaMs", row["gcMs"] - prev["gcMs"])
        if row["queueMs"] > GAP:
            self.warn("记录写入排队超过 30 秒")
        self.count += 1
        self.last = row
        if row["online"] >= 200:
            self.at200 += 1
            if self.since200 is None:
                self.since200 = row["elapsedMs"]
            self.span200 = max(self.span200, row["elapsedMs"] - self.since200)
        else:
            self.since200 = None
        if row["p95Ns"] >= 0:
            self.measured += 1
            if row["intervalMaxNs"] > self.peaks.get("intervalMaxNs", -1):
                self.longest = {k: row[k] for k in ("seq", "elapsedMs", "phase", "intervalId", "intervalMaxNs")}
            self.slow_windows += int(row["intervalMaxNs"] > 100_000_000)
            if row["p95Ns"] > self.peaks.get("p95Ns", -1):
                self.slowest = {k: row[k] for k in ("seq", "elapsedMs", "phase", "slowId", "slowSamples", "p95Ns")}
        for key in ("online", "heapBytes", "directBytes", "threads", "openFiles", "p95Ns", "p99Ns", "maxNs",
                    "interval95Ns", "interval99Ns", "intervalMaxNs", "regions", "missing", "queueMs", "scanNs"):
            maximum(self.peaks, key, row[key])
        phase = self.phases.setdefault(row["phase"], {"samples": 0, "at200": 0})
        phase["samples"] += 1
        phase["at200"] += int(row["online"] >= 200)
        for key in ("online", "p95Ns", "maxNs", "interval95Ns", "intervalMaxNs"):
            maximum(phase, key, row[key])
        day = (row["elapsedMs"] - self.first["elapsedMs"]) // DAY + 1
        require(day <= 365, "单场记录超出范围")
        daily = self.days.setdefault(day, {"samples": 0, "lowHeap": row["heapBytes"]})
        daily["samples"] += 1
        daily["endCounts"] = {k: row[k] for k in COUNTERS if row[k] >= 0}
        daily["lowHeap"] = min(daily["lowHeap"], row["heapBytes"])
        for key in ("online", "heapBytes", "threads", "openFiles", "directBytes", "p95Ns", "maxNs", "intervalMaxNs"):
            maximum(daily, key, row[key])

    def close(self, end, closed):
        for item in (end,) if closed is None else (closed, end):
            require(item.get("run") == self.begin["run"] and integer(item, "pid", 1) == self.begin["pid"],
                    "结束记录与启动进程不符")
        finish = integer(end, "finishedMs")
        runtime = integer(end, "runtimeMs")
        if closed is not None:
            require(integer(closed, "jvmStartMs") == self.last["jvmStartMs"], "关停时进程不同")
            if integer(closed, "dropped") or integer(closed, "attempted") != self.count:
                self.warn("关停清点发现漏采")
            tail = integer(closed, "elapsedMs") - self.last["elapsedMs"]
            wall = integer(closed, "wallMs")
            if not 0 <= tail <= GAP or abs(wall - self.last["wallMs"] - tail) > 5000 or wall > finish + 5000:
                self.warn("尾部采样不连续")
            if runtime + 5000 < closed["elapsedMs"]:
                self.warn("进程时长与采样不符")
        if abs(finish - self.begin["startedMs"] - runtime) > 5000:
            self.warn("进程时长与系统时钟不符")
        if integer(end, "exitCode", -2**31) != 0:
            self.warn("游戏进程异常退出")
        if any(integer(end, k) != 1 for k in ("ready", "start", "stop", "closed", "saved")):
            self.warn("未核实一次完整开服、记录器关闭和保存结束")
        if end.get("ordered") is not True:
            self.warn("开服、记录器关闭与停服次序异常")
        for field, reason in (("saveErrors", "出现存盘异常"), ("errors", "日志有错误"),
                              ("exceptions", "插件抛出异常"), ("timeouts", "出现心跳超时")):
            if integer(end, field):
                self.warn(reason)
        for key, reason in (("invalidLists", "名单读取失败"), ("incomplete", "停机保存未完成"),
                            ("recorderErrors", "记录器报错")):
            if key in end and integer(end, key):
                self.warn(reason)

    def result(self, end):
        duration = self.last["elapsedMs"] - self.first["elapsedMs"]
        if end is not None and not self.measured:
            self.warn("没有有效地区统计")
        if end is not None and self.count < 2:
            self.warn("少于两个采样点")
        if end is None:
            age = utc_now() - self.last["wallMs"]
            if age > GAP or age < -5000:
                self.warn("末次采样已过期或时钟不符")
        else:
            age = None
        intact = end is not None and not self.alerts
        return dict(run=self.begin["run"], program=self.begin["program"], server=self.begin["server"],
                    recorder=self.begin["recorder"], plugins=self.begin["plugins"], settings=self.begin["settings"],
                    platform=self.begin["platform"], mode=self.begin["mode"], pluginCount=self.begin["pluginCount"],
                    heapMiB=self.begin["heapMiB"], startFreeBytes=self.begin["freeBytes"],
                    finished=end is not None, intact=intact, samples=self.count, measured=self.measured,
                    observedMs=duration, maxGapMs=self.max_gap, longGaps=self.gaps, lastAgeMs=age,
                    durationTier=tier(duration) if intact else "未确认", warnings=self.alerts, peak=self.peaks,
                    slowestP95=self.slowest, longestInterval=self.longest, windowsOver100ms=self.slow_windows,
                    days=self.days, phases=self.phases, samplesAt200=self.at200,
                    consecutive200SampleSpanMs=self.span200, totals={k: self.last[k] for k in COUNTERS if self.last[k] >= 0},
                    process=process_numbers(end) if end is not None else {},
                    targetAccepted=False)


def analyze(folder, live=False, *, timeline=None):
    directory(folder)
    require(RUN.fullmatch(folder.name), "请指定 observations 下的单次运行目录")
    begin = metadata(folder / "begin.json")
    check_begin(begin, folder.name)
    state = Run(begin)
    end_file = folder / "exit.json"
    closed = folder / "closed.json"
    samples = folder / "samples.tsv"
    regular(samples)
    has_end = os.path.lexists(end_file)
    checksum = hashlib.sha256()
    with samples.open("rb") as source:
        header = source.readline(2049)
        require(header == ("\t".join(COLUMNS) + "\n").encode("ascii"), "记录表头不匹配")
        checksum.update(header)
        for number, line in enumerate(iter(lambda: source.readline(2049), b""), 2):
            require(number <= 1_000_001, "记录超过单次复核上限")
            try:
                sample = decode(line, begin)
                state.add(sample)
                if timeline is not None:
                    timeline.add(sample)
            except (ValueError, UnicodeError) as error:
                reason = str(error) if isinstance(error, Invalid) else "字符或数字无效"
                raise Invalid(f"第 {number} 行 {reason}") from None
            checksum.update(line)
    require(state.last is not None, "没有采样，不能认定持续时间")
    end = metadata(end_file) if has_end else None
    if end is None:
        if not live:
            state.warn("缺少退出记录，可能仍在运行或已经中断")
        if os.path.lexists(closed):
            state.warn("记录器已关闭，尚未核实游戏进程退出")
    else:
        if end.get("samples") != checksum.hexdigest() or end.get("begin") != digest(folder / "begin.json"):
            state.warn("起始文件或采样指纹不符")
        if not os.path.lexists(closed):
            state.warn("记录器未完成关停清点")
            state.close(end, None)
        else:
            if end.get("marker") != digest(closed):
                state.warn("关停清点指纹不符")
            state.close(end, metadata(closed))
    return state.result(end)


def compact(n, divisor=1):
    return "未测" if n is None or n < 0 else f"{n/divisor:,.2f}"


def describe(row):
    peak, process = row["peak"], row["process"]
    condition = "记录完整" if row["intact"] else "需复核" if row["warnings"] else "采样中，待停服确认"
    print(f"{condition}  ·  {row['durationTier']}  ·  {row['platform']}  ·  单个游戏进程")
    print(f"核心 {row['program'][:16]}  ·  记录器 {row['recorder'][:16]}  ·  插件共 {row['pluginCount']} 份")
    print(f"首末样本相隔 {row['observedMs']/3600000:.4f} 小时，{row['samples']} 份，"
          f"最长间隔 {row['maxGapMs']/1000:.3f} 秒，超过 30 秒 {row['longGaps']} 次。")
    if row["lastAgeMs"] is not None:
        print(f"最后一份距现在 {row['lastAgeMs']/1000:.1f} 秒。尚无完整退出凭据。")
    print(f"采样在线峰值 {peak['online']} 人，达到 200 人 {row['samplesAt200']} 份，"
          f"连续达标样本首末相隔最长 {row['consecutive200SampleSpanMs']/1000:.1f} 秒。")
    print(f"有地区读数 {row['measured']} 份。窗口内各地区 P95、P99、单刻耗时的最高值依次为 "
          + "、".join(compact(peak.get(k), 1e6) for k in ("p95Ns", "p99Ns", "maxNs")) + " 毫秒。")
    print("相邻刻间隔的 P95、P99、最长值各自最高为 "
          + "、".join(compact(peak.get(k), 1e6) for k in ("interval95Ns", "interval99Ns", "intervalMaxNs"))
          + f" 毫秒，超过 100 毫秒的窗口 {row['windowsOver100ms']} 份。相邻窗口会重叠。")
    if row["longestInterval"]:
        event = row["longestInterval"]
        print(f"最长间隔出现在第 {event['seq']} 份，地区 #{event['intervalId']}，阶段 {event['phase']}。")
    print(f"堆峰值 {compact(peak.get('heapBytes'), 1048576)} MiB，直接内存峰值 "
          f"{compact(peak.get('directBytes'), 1048576)} MiB，线程峰值 {peak['threads']}。")
    print(f"单次采集最长 {compact(peak.get('scanNs'), 1e6)} 毫秒，写入排队最长 "
          f"{compact(peak.get('queueMs'))} 毫秒，单个间隔内 GC 累计最多 {compact(peak.get('gcDeltaMs'))} 毫秒。")
    if len(row["days"]) > 1:
        print("从第一份采样起，每 24 小时分组。末组可能只有最后一个采样点。")
        for day, item in row["days"].items():
            print(f"第 {day} 天 · {item['samples']} 份 · 在线最高 {item['online']} 人 · "
                  f"堆 {compact(item['lowHeap'], 1048576)} 至 {compact(item['heapBytes'], 1048576)} MiB · "
                  f"线程最多 {item['threads']} · 最长刻间隔 {compact(item.get('intervalMaxNs'), 1e6)} 毫秒")
    print(f"最后样本累计进入 {row['totals']['joins']}，退出 {row['totals']['quits']}，"
          f"踢出 {row['totals']['kicks']}，传送事件 {row['totals']['teleports']}，开窗事件 {row['totals']['opens']}。")
    if process:
        show_process(process)
    for reason in row["warnings"]:
        print("需查 ·", reason)
    if (row["warnings"] == ["没有有效地区统计"] and peak.get("regions") == peak["online"] == 0
            and row["totals"]["joins"] == row["totals"]["quits"] == row["totals"]["kicks"] == 0):
        print("所有采样均未见活跃地区。空服重开时可能没有区块在运转。本次已确认游戏正常保存退出，"
              "缺少地区读数，无法验收。请在另一次试验中让白名单测试角色进服后再看。")
    print("只复核本次采样。时长、在线读数和人工负载标记不能证明真实业务、高峰稳定性或迁服通过。")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("session", type=Path, help="指定 observations 下的一次运行目录")
    parser.add_argument("--live", action="store_true", help="只看进行中的采样，未结束仍返回 2")
    output = parser.add_mutually_exclusive_group()
    output.add_argument("--json", action="store_true", help="只打印脱敏摘要")
    output.add_argument("--html", type=Path, help="导出单场离线时间图，需指定记录目录外的新文件")
    args = parser.parse_args(argv)
    timeline = None
    if args.html:
        try:
            import longrun_view
        except ImportError:
            print("缺少时间图组件，请核对长跑包。")
            return 3
        timeline = longrun_view.Timeline()
    try:
        result = analyze(args.session, args.live, timeline=timeline)
    except (OSError, Invalid) as error:
        result = incomplete(args.session, error)
    if args.html:
        try:
            longrun_view.export(args.html, args.session, result, timeline)
        except (OSError, ValueError) as error:
            print(str(error) if isinstance(error, longrun_view.Invalid) else "时间图写入失败，请检查目录和权限。")
            return 3
        print("已导出离线记录，请在浏览器打开指定的 HTML 文件。")
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    elif "error" in result:
        print("无法确认本次运行 · " + result["error"])
        show_process(result["process"])
    else:
        describe(result)
    if "error" in result:
        return 3
    return 3 if result["warnings"] else 0 if result["intact"] else 2


if __name__ == "__main__":
    sys.exit(main())
