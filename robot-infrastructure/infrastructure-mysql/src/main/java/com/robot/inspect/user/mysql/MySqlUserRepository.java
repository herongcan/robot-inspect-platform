package com.robot.inspect.user.mysql;

import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;

public class MySqlUserRepository implements UserRepository, SecurityAudit {
    private static final String ENABLED = "ENABLED";
    private final UserMapper mapper;

    public MySqlUserRepository(UserMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<Credentials> findCredentials(String username) {
        return Optional.ofNullable(mapper.findCredentials(username)).map(row ->
                new Credentials(row.userId, row.passwordHash, ENABLED.equals(row.status), row.securityVersion));
    }

    @Override
    public Optional<Profile> findProfile(String userId) {
        var rows = mapper.findProfile(userId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var first = rows.getFirst();
        var roles = EnumSet.noneOf(Role.class);
        for (var row : rows) {
            roles.add(Role.fromCode(row.roleCode()));
        }
        return Optional.of(new Profile(first.username(), new UserSecurity(first.userId(), ENABLED.equals(first.status()),
                first.securityVersion(), roles)));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean insertInitialAdmin(String userId, String username, String passwordHash) {
        Long roleId = mapper.lockAdminRole();
        if (roleId == null) {
            throw new IllegalStateException("ADMIN role is not initialized");
        }
        if (mapper.anyAdminOrName(roleId, username)) {
            return false;
        }
        var row = new UserMapper.UserRow();
        row.userId = userId;
        row.username = username;
        row.passwordHash = passwordHash;
        row.status = ENABLED;
        if (mapper.insert(row) != 1 || mapper.bindAdmin(userId, roleId) != 1) {
            throw new IllegalStateException("Admin initialization failed");
        }
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean recordLogin(String userId, long securityVersion, Instant loginTime) {
        return mapper.recordLogin(userId, securityVersion, loginTime) == 1;
    }

    @Override
    public void append(Event event) {
        int inserted;
        try {
            inserted = mapper.appendAudit(event);
        } catch (DuplicateKeyException duplicate) {
            if (!mapper.sameAudit(event)) {
                throw new IllegalStateException("Conflicting audit replay");
            }
            return;
        }
        if (inserted != 1) {
            throw new IllegalStateException("Audit insert failed");
        }
    }
}
