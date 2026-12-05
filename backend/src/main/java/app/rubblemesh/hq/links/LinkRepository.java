package app.rubblemesh.hq.links;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Plain JDBC over the {@code mesh_link} table (schema.sql). */
@Repository
public class LinkRepository {
    private static final String COLUMNS = "from_id, to_id, rssi, observed_at, from_mode";

    private final JdbcTemplate jdbc;

    public LinkRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<MeshLink> find(String from, String to) {
        return jdbc.query("SELECT " + COLUMNS + " FROM mesh_link WHERE from_id = ? AND to_id = ?", LinkRepository::map, from, to)
                .stream().findFirst();
    }

    public List<MeshLink> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM mesh_link", LinkRepository::map);
    }

    public void save(MeshLink l) {
        jdbc.update("MERGE INTO mesh_link (" + COLUMNS + ") KEY (from_id, to_id) VALUES (?,?,?,?,?)",
                l.from(), l.to(), l.rssi(), l.observedAt(), l.fromMode());
    }

    private static MeshLink map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new MeshLink(rs.getString("from_id"), rs.getString("to_id"), rs.getInt("rssi"),
                rs.getLong("observed_at"), rs.getString("from_mode"));
    }
}
