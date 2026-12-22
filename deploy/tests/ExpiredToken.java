import com.robot.inspect.common.security.*;
import java.time.Clock;
import java.util.*;

class ExpiredToken {
    public static void main(String[] args) {
        var principal = new UserSecurity(args[0], true, 0, Set.of(Role.ADMIN));
        var tokens = new JwtAccessTokens(HexFormat.of().parseHex(System.getenv("ROBOT_JWT_SECRET")),
                "robot-platform", "robot-api", Clock.offset(Clock.systemUTC(), JwtAccessTokens.LIFETIME.negated()),
                id -> Optional.of(principal));
        String token = tokens.issue(principal.userId(), principal.securityVersion());
        if (!principal.equals(tokens.verify(token))) {
            throw new AssertionError("Invalid token fixture");
        }
        System.out.print(token);
    }
}
