package com.cmos.netdiag.route;

/**
 * 固定节拍器。
 *
 * 长测里最容易写错的就是「干完活再 sleep(周期)」——单次采样的耗时会累加进去，
 * 1 秒的节拍实测能漂到 1.2 秒，跑 30 分钟少掉几百行，时间轴和 GPS 轨迹都对不上。
 * 这里按「起点 + n×周期」算下一次该醒的时刻。
 *
 * 另一个坑是落后太多时的补救：如果某次采样本该 1 秒却花了 5 秒（比如切网时
 * getCellInfo 卡住），n 会一路追赶，导致接下来几帧不再 sleep、瞬间补写好几行。
 * 落后超过一个周期就重新对齐，宁可少写一行也不要突发。
 */
final class RouteTicker {

    private final long periodMs;
    private final LongSupplier clock;
    private long t0;
    private long n;

    interface LongSupplier {
        long get();
    }

    RouteTicker(long periodMs, LongSupplier clock) {
        this.periodMs = Math.max(1, periodMs);
        this.clock = clock;
        this.t0 = clock.get();
    }

    /** 下一次该醒还有多久；返回 0 表示应当立刻执行 */
    long nextWaitMs() {
        long now = clock.get();
        long nextAt = t0 + n * periodMs;
        if (now - nextAt > periodMs) {
            t0 = now;
            n = 0;
            nextAt = now;
        }
        n++;
        return Math.max(0, nextAt - now);
    }

    long periodMs() {
        return periodMs;
    }
}
