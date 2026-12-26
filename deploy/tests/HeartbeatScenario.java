import com.robot.inspect.simulator.SimulatorConfig;
import com.robot.inspect.simulator.SimulatorRunner;
import java.nio.file.Path;
import java.util.Scanner;

class HeartbeatScenario {
    public static void main(String[] args) throws Exception {
        var config = SimulatorConfig.load(Path.of(args[0]));
        String id = config.devices().getFirst().deviceId();
        try (var runner = new SimulatorRunner(config); var input = new Scanner(System.in)) {
            runner.startAll();
            System.out.println("ready");
            while (input.hasNextLine()) {
                switch (input.nextLine()) {
                    case "pause" -> {
                        runner.telemetryOnly(id, true);
                        runner.replayHeartbeat(id, false);
                        runner.replayHeartbeat(id, true);
                    }
                    case "resume" -> {
                        runner.telemetryOnly(id, false);
                        runner.stop(id);
                        runner.start(id);
                    }
                    case "stop" -> runner.stop(id);
                    case "alarm-fault" -> runner.temperatureSample(id, true);
                    case "alarm-recover" -> runner.temperatureSample(id, false);
                    default -> throw new IllegalArgumentException();
                }
                System.out.println("ok");
            }
        }
    }
}
