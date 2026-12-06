package app.rubblemesh.hq.profiles;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Plain JDBC over the {@code victim_profile} table (schema.sql). */
@Repository
public class ProfileRepository {
    private final JdbcTemplate jdbc;

    public ProfileRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<VictimProfile> find(String nodeId) {
        return jdbc.query("SELECT node_id, record_version, ciphertext FROM victim_profile WHERE node_id = ?",
                (rs, row) -> new VictimProfile(rs.getString("node_id"), rs.getLong("record_version"),
                        rs.getString("ciphertext")), nodeId).stream().findFirst();
    }

    public void save(VictimProfile p) {
        jdbc.update("MERGE INTO victim_profile (node_id, record_version, ciphertext) KEY (node_id) VALUES (?,?,?)",
                p.nodeId(), p.recordVersion(), p.ciphertext());
    }
}
