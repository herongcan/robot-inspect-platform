package com.robot.inspect.patrol.mysql;

import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import com.robot.inspect.patrol.application.PatrolRecords;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Optional;

public class MySqlPatrolRecords implements PatrolRecords.Repository {
    private static final String SELECT = """
            SELECT record_id,task_id,device_id,route_id,point_id,metric,value,result,abnormal_info,attachment_url,detected_at
            FROM patrol_record
            """;
    private static final RowMapper<PatrolRecords.Record> ROW = (row, index) -> new PatrolRecords.Record(
            row.getString(1),row.getString(2),row.getString(3),row.getString(4),row.getString(5),
            row.getString(6),row.getString(7),row.getString(8),row.getString(9),row.getString(10),
            row.getTimestamp(11).toInstant());

    private final JdbcTemplate jdbc;
    MySqlPatrolRecords(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<PatrolRecords.Record> find(PatrolRecords.Query query, PageRequest page) {
        var filters = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<Object>();
        add(filters,args,"task_id = ?",query.taskId());
        add(filters,args,"device_id = ?",query.deviceId());
        add(filters,args,"route_id = ?",query.routeId());
        add(filters,args,"point_id = ?",query.pointId());
        add(filters,args,"metric = ?",query.metric());
        add(filters,args,"detected_at >= ?",query.start() == null ? null : Timestamp.from(query.start()));
        add(filters,args,"detected_at < ?",query.end() == null ? null : Timestamp.from(query.end()));
        long count = jdbc.queryForObject("SELECT COUNT(*) FROM patrol_record" + filters,Long.class,args.toArray());
        args.add(page.pageSize());
        args.add(page.offset());
        return new PageResult<>(count,jdbc.query(SELECT+filters+" ORDER BY detected_at DESC,id DESC LIMIT ? OFFSET ?",
                ROW,args.toArray()));
    }

    @Override
    public Optional<PatrolRecords.Record> get(String id) {
        return jdbc.query(SELECT+" WHERE record_id=?",ROW,id).stream().findFirst();
    }

    private static void add(StringBuilder where, ArrayList<Object> args,String predicate,Object value) {
        if (value != null) {
            where.append(" AND ").append(predicate);
            args.add(value);
        }
    }
}
