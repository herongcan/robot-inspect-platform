package com.robot.inspect.command.application;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DefaultRobotDispatchStrategy implements DispatchPolicy {
    private final double distance;
    private final double battery;
    private final double ability;
    private final double load;

    public DefaultRobotDispatchStrategy(@Value("${robot.dispatch.distance-weight:0.35}") double distance,
                                        @Value("${robot.dispatch.battery-weight:0.25}") double battery,
                                        @Value("${robot.dispatch.ability-weight:0.25}") double ability,
                                        @Value("${robot.dispatch.load-weight:0.15}") double load) {
        if (!java.util.stream.DoubleStream.of(distance, battery, ability, load)
                .allMatch(value -> Double.isFinite(value) && value >= 0)
                || Math.abs(distance + battery + ability + load - 1) > 0.000001) {
            throw new IllegalArgumentException("Invalid dispatch weights");
        }
        this.distance = distance;
        this.battery = battery;
        this.ability = ability;
        this.load = load;
    }

    @Override
    public double score(double meters, double percent, double coverage, double assigned) {
        return distance / (1 + meters) + battery * percent / 100 + ability * coverage + load / (1 + assigned);
    }
}
