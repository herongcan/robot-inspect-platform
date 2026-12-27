package com.robot.inspect.user.mysql;

import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserManagementException;
import com.robot.inspect.user.application.UserManagementRepository;
import com.robot.inspect.user.application.UserRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

public class MySqlUserRepository implements UserRepository, SecurityAudit, UserManagementRepository {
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
    public Optional<UserState> findById(String userId) {
        var rows = mapper.findManagedUser(userId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var first = rows.getFirst();
        var roles = EnumSet.noneOf(Role.class);
        for (var row : rows) {
            if (row.roleCode() != null) {
                roles.add(Role.fromCode(row.roleCode()));
            }
        }
        return Optional.of(new UserState(first.userId(), first.username(), ENABLED.equals(first.status()),
                first.securityVersion(), first.lastLoginAt(), roles));
    }

    @Override
    public void lockAdminRole() {
        if (mapper.lockAdminRole() == null) {
            throw new IllegalStateException("ADMIN role is not initialized");
        }
    }

    @Override
    public long countEnabledAdmins() {
        return mapper.countEnabledAdmins();
    }

    @Override
    public java.util.List<String> listIds(int limit, long offset) {
        return mapper.listManagedUserIds(limit, offset);
    }

    @Override
    public long countUsers() {
        return mapper.countUsers();
    }

    @Override
    public void insert(String userId, String username, String passwordHash) {
        var row = new UserMapper.UserRow();
        row.userId = userId;
        row.username = username;
        row.passwordHash = passwordHash;
        row.status = ENABLED;
        try {
            if (mapper.insert(row) != 1) {
                throw new IllegalStateException("User insert failed");
            }
        } catch (DuplicateKeyException duplicate) {
            throw new UserManagementException(UserManagementException.Kind.CONFLICT);
        }
    }

    @Override
    public void updateIdentity(String userId, String username, String passwordHash, long securityVersion) {
        if (mapper.updateManagedUser(userId, username, passwordHash, securityVersion) != 1) {
            throw new IllegalStateException("User identity update failed");
        }
    }

    @Override
    public void updateEnabled(String userId, boolean enabled, long securityVersion) {
        if (mapper.updateManagedEnabled(userId, enabled ? ENABLED : "DISABLED", securityVersion) != 1) {
            throw new IllegalStateException("User status update failed");
        }
    }

    @Override
    public void replaceRoles(String userId, Set<Role> roles, long securityVersion) {
        mapper.deleteManagedUserRoles(userId);
        for (Role role : roles.stream().sorted().toList()) {
            if (mapper.bindManagedRole(userId, role.name()) != 1) {
                throw new IllegalStateException("Fixed role unavailable");
            }
        }
        if (mapper.updateManagedSecurityVersion(userId, securityVersion) != 1) {
            throw new IllegalStateException("User security version update failed");
        }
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
