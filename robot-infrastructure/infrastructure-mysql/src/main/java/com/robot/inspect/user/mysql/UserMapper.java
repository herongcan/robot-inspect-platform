package com.robot.inspect.user.mysql;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.robot.inspect.user.application.SecurityAudit;
import org.apache.ibatis.annotations.*;

import java.time.Instant;
import java.util.List;

@Mapper
public interface UserMapper extends BaseMapper<UserMapper.UserRow> {
    @TableName("sys_user")
    final class UserRow {
        @TableId(type = IdType.AUTO)
        public Long id;
        public String userId;
        public String username;
        public String passwordHash;
        public String status;
        public long securityVersion;
    }

    record ProfileRow(String userId, String username, String status, long securityVersion, String roleCode) {}

    record ManagedUserRow(String userId, String username, String status, long securityVersion,
                          Instant lastLoginAt, String roleCode) {}

    @Select("SELECT id FROM sys_role WHERE role_code = 'ADMIN' FOR UPDATE")
    Long lockAdminRole();

    @Select("""
            SELECT EXISTS(SELECT 1 FROM sys_user_role WHERE role_id = #{roleId})
                OR EXISTS(SELECT 1 FROM sys_user WHERE username = #{username})
            """)
    boolean anyAdminOrName(@Param("roleId") long roleId, @Param("username") String username);

    @Insert("INSERT INTO sys_user_role (user_id, role_id) VALUES (#{userId}, #{roleId})")
    int bindAdmin(@Param("userId") String userId, @Param("roleId") long roleId);

    @Select("""
            SELECT user_id AS userId, password_hash AS passwordHash, status, security_version AS securityVersion
            FROM sys_user WHERE username = #{username}
            """)
    UserRow findCredentials(@Param("username") String username);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            SELECT u.user_id AS userId, u.username, u.status, u.security_version AS securityVersion,
                   r.role_code AS roleCode
            FROM sys_user u JOIN sys_user_role ur ON ur.user_id = u.user_id
            JOIN sys_role r ON r.id = ur.role_id WHERE u.user_id = #{userId}
            """)
    List<ProfileRow> findProfile(@Param("userId") String userId);

    @Update("""
            UPDATE sys_user SET last_login_at = #{loginTime}, version = version + 1
            WHERE user_id = #{userId} AND status = 'ENABLED' AND security_version = #{securityVersion}
            """)
    int recordLogin(@Param("userId") String userId, @Param("securityVersion") long securityVersion,
                    @Param("loginTime") Instant loginTime);

    @Insert("""
            INSERT INTO sys_audit_log (operation_id, stage, attempt, actor_id, target_type, target_id,
                                       action_code, outcome, reason_code, trace_id, occurred_at)
            VALUES (#{event.operationId}, #{event.stage}, #{event.attempt}, #{event.actorId}, #{event.targetType},
                    #{event.targetId}, #{event.action}, #{event.outcome}, #{event.reason}, #{event.traceId}, #{event.occurredAt})
            """)
    int appendAudit(@Param("event") SecurityAudit.Event event);

    @Select("""
            SELECT COUNT(*) FROM sys_audit_log WHERE operation_id = #{event.operationId}
            AND stage = #{event.stage} AND attempt = #{event.attempt} AND actor_id <=> #{event.actorId}
            AND target_type = #{event.targetType} AND target_id <=> #{event.targetId}
            AND action_code = #{event.action} AND outcome = #{event.outcome} AND reason_code = #{event.reason}
            AND trace_id = #{event.traceId} AND occurred_at = #{event.occurredAt}
            """)
    boolean sameAudit(@Param("event") SecurityAudit.Event event);

    @Select("""
            SELECT u.user_id AS userId, u.username, u.status, u.security_version AS securityVersion,
                   u.last_login_at AS lastLoginAt, r.role_code AS roleCode
            FROM sys_user u
            LEFT JOIN sys_user_role ur ON ur.user_id = u.user_id
            LEFT JOIN sys_role r ON r.id = ur.role_id
            WHERE u.user_id = #{userId}
            ORDER BY r.id
            """)
    List<ManagedUserRow> findManagedUser(@Param("userId") String userId);

    @Select("SELECT user_id FROM sys_user ORDER BY id LIMIT #{limit} OFFSET #{offset}")
    List<String> listManagedUserIds(@Param("limit") int limit, @Param("offset") long offset);

    @Select("SELECT COUNT(*) FROM sys_user")
    long countUsers();

    @Select("""
            SELECT COUNT(*) FROM sys_user u
            JOIN sys_user_role ur ON ur.user_id = u.user_id
            JOIN sys_role r ON r.id = ur.role_id
            WHERE r.role_code = 'ADMIN' AND u.status = 'ENABLED'
            """)
    long countEnabledAdmins();

    @Delete("DELETE FROM sys_user_role WHERE user_id = #{userId}")
    int deleteManagedUserRoles(@Param("userId") String userId);

    @Insert("""
            INSERT INTO sys_user_role (user_id, role_id)
            SELECT #{userId}, id FROM sys_role WHERE role_code = #{roleCode}
            """)
    int bindManagedRole(@Param("userId") String userId, @Param("roleCode") String roleCode);

    @Update("""
            UPDATE sys_user
            SET username = COALESCE(#{username,jdbcType=VARCHAR}, username),
                password_hash = COALESCE(#{passwordHash,jdbcType=VARCHAR}, password_hash),
                security_version = #{securityVersion}
            WHERE user_id = #{userId}
            """)
    int updateManagedUser(@Param("userId") String userId, @Param("username") String username,
                          @Param("passwordHash") String passwordHash,
                          @Param("securityVersion") long securityVersion);

    @Update("""
            UPDATE sys_user SET status = #{status}, security_version = #{securityVersion}
            WHERE user_id = #{userId}
            """)
    int updateManagedEnabled(@Param("userId") String userId, @Param("status") String status,
                             @Param("securityVersion") long securityVersion);

    @Update("""
            UPDATE sys_user SET security_version = #{securityVersion}
            WHERE user_id = #{userId}
            """)
    int updateManagedSecurityVersion(@Param("userId") String userId,
                                     @Param("securityVersion") long securityVersion);
}
