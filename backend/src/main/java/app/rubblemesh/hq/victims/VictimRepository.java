package app.rubblemesh.hq.victims;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Plain JDBC over the single {@code victim} table (schema.sql). */
@Repository
public class VictimRepository {
    private static final String COLUMNS = "node_id, record_version, created_at, lat, lon, accuracy_m, floor_no, dh_dm, "
            + "battery, node_mode, tags, base_priority, observed_at, last_rssi, status, updated_at";

    private final JdbcTemplate jdbc;

    public VictimRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Victim> find(String nodeId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM victim WHERE node_id = ?", VictimRepository::map, nodeId)
                .stream().findFirst();
    }

    public List<Victim> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM victim", VictimRepository::map);
    }

    public void save(Victim v) {
        jdbc.update("MERGE INTO victim (" + COLUMNS + ") KEY (node_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                v.nodeId(), v.recordVersion(), v.createdAt(), v.lat(), v.lon(), v.accuracyM(), v.floor(), v.dhDm(),
                v.battery(), v.mode(), String.join(",", v.tags()), v.basePriority(), v.observedAt(), v.lastRssi(),
                v.status().name(), v.updatedAt());
    }

    private static Victim map(ResultSet rs, int row) throws SQLException {
        String tags = rs.getString("tags");
        return new Victim(
                rs.getString("node_id"),
                rs.getLong("record_version"),
                rs.getLong("created_at"),
                rs.getObject("lat", Double.class),
                rs.getObject("lon", Double.class),
                rs.getObject("accuracy_m", Integer.class),
                rs.getObject("floor_no", Integer.class),
                rs.getObject("dh_dm", Integer.class),
                rs.getInt("battery"),
                rs.getString("node_mode"),
                tags.isEmpty() ? List.of() : Arrays.asList(tags.split(",")),
                rs.getInt("base_priority"),
                rs.getLong("observed_at"),
                rs.getObject("last_rssi", Integer.class),
                Status.valueOf(rs.getString("status")),
                rs.getLong("updated_at"));
    }
}
