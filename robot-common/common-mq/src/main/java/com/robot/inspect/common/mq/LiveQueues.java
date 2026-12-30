package com.robot.inspect.common.mq;

import java.util.List;

public final class LiveQueues {
    public static final String FIRST = Uplink.LIVE + ".0";
    public static final String SECOND = Uplink.LIVE + ".1";
    public static final String THIRD = Uplink.LIVE + ".2";
    public static final String FOURTH = Uplink.LIVE + ".3";
    public static final List<String> PARTITIONS = List.of(FIRST, SECOND, THIRD, FOURTH);

    private LiveQueues() {}

    public static String destination(boolean partitioned, String deviceId) {
        return partitioned ? PARTITIONS.get(Math.floorMod(deviceId.hashCode(), PARTITIONS.size())) : Uplink.LIVE;
    }
}
