package com.robot.inspect.simulator;

import org.eclipse.paho.client.mqttv3.MqttException;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

public final class SimulatorRunner implements AutoCloseable {
    private final Map<String, MqttSession> sessions = new LinkedHashMap<>();
    private boolean closed;

    public SimulatorRunner(SimulatorConfig config) throws IOException, GeneralSecurityException {
        var tls = config.socketFactory();
        for (var device : config.devices()) {
            sessions.put(device.deviceId(), new MqttSession(config, device, tls));
        }
    }

    public synchronized void startAll() throws IOException, MqttException {
        ensureOpen();
        var started = new ArrayList<MqttSession>();
        try {
            for (var session : sessions.values()) {
                if (!session.isRunning()) {
                    session.start();
                    started.add(session);
                }
            }
        } catch (IOException | MqttException | RuntimeException failure) {
            started.forEach(MqttSession::close);
            throw failure;
        }
    }

    public synchronized void start(String deviceId) throws IOException, MqttException {
        ensureOpen();
        session(deviceId).start();
    }

    public synchronized void stop(String deviceId) {
        session(deviceId).close();
    }

    public void telemetryOnly(String deviceId, boolean enabled) {
        session(deviceId).telemetryOnly(enabled);
    }

    public void replayHeartbeat(String deviceId, boolean older) throws MqttException {
        session(deviceId).replayHeartbeat(older);
    }

    public boolean isRunning(String deviceId) {
        return session(deviceId).isRunning();
    }

    public void temperatureSample(String deviceId, boolean fault) throws IOException, MqttException {
        session(deviceId).temperatureSample(fault);
    }

    private MqttSession session(String deviceId) {
        MqttSession session = sessions.get(deviceId);
        if (session == null) {
            throw new IllegalArgumentException("Unknown device");
        }
        return session;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Simulator closed");
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        sessions.values().forEach(MqttSession::close);
    }

    public static void main(String[] args) {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected a simulator configuration file");
        }
        try {
            var runner = new SimulatorRunner(SimulatorConfig.load(Path.of(args[0])));
            Runtime.getRuntime().addShutdownHook(new Thread(runner::close, "simulator-shutdown"));
            runner.startAll();
        } catch (IOException | GeneralSecurityException | MqttException | RuntimeException failure) {
            throw new IllegalStateException("Simulator startup failed: " + failure.getClass().getSimpleName());
        }
    }
}
