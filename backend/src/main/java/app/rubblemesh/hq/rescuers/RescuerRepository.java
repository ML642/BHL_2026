package app.rubblemesh.hq.rescuers;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Plain JDBC over the {@code rescuer} table (schema.sql). */
@Repository
public class RescuerRepository {
    private static final String COLUMNS = "rescuer_id, lat, lon, accuracy_m, updated_at";

    private final JdbcTemplate jdbc;

    public RescuerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<RescuerPosition> find(String rescuerId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM rescuer WHERE rescuer_id = ?", RescuerRepository::map, rescuerId)
                .stream().findFirst();
    }

    public List<RescuerPosition> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM rescuer ORDER BY rescuer_id", RescuerRepository::map);
    }

    public void save(RescuerPosition r) {
        jdbc.update("MERGE INTO rescuer (" + COLUMNS + ") KEY (rescuer_id) VALUES (?,?,?,?,?)",
                r.rescuerId(), r.lat(), r.lon(), r.accuracyM(), r.updatedAt());
    }

    private static RescuerPosition map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        int accuracy = rs.getInt("accuracy_m");
        return new RescuerPosition(rs.getString("rescuer_id"), rs.getDouble("lat"), rs.getDouble("lon"),
                rs.wasNull() ? null : accuracy, rs.getLong("updated_at"));
    }
}
