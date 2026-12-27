package com.robot.inspect.command.application;

public interface DispatchPolicy {
    double score(double meters, double percent, double coverage, double assigned);
}
