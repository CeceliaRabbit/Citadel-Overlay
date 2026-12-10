package ctioverlay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.sqlite.JDBC;

/**
 * Readings for one server. "blocks" holds what is currently known about each block;
 * "replies" is an append-only history of every reply received.
 *
 * Only chunk columns that have been asked for are held in memory. All methods are called on
 * the main thread. All database work runs on {@code io}, which must be a single thread so that
 * results come back in the order the work was queued.
 */
final class Store {
    record Pos(int x, int y, int z) {}
    record Entry(String health, String type, String group, long time) {}
    record Column(String dimension, int x, int z) {}

    private static final System.Logger LOG = System.getLogger("cti-overlay");

    private final Connection db;
    private final String server;
    private final Executor io;
    private final Executor main;
    private final Map<Column, Map<Pos, Entry>> loaded = new HashMap<>();
    private final Set<Column> pending = new HashSet<>();
    /** Bumped by clear(), so results queued before it are dropped. */
    private int generation;

    static Connection open(Path file) throws Exception {
        Files.createDirectories(file.getParent());
        Connection db = JDBC.createConnection("jdbc:sqlite:" + file.toAbsolutePath(), new Properties());
        try (Statement s = db.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA synchronous=NORMAL");
            s.execute("CREATE TABLE IF NOT EXISTS blocks (server TEXT NOT NULL, dimension TEXT NOT NULL,"
                + " x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, health TEXT, type TEXT,"
                + " group_name TEXT, time INTEGER NOT NULL, PRIMARY KEY (server, dimension, x, y, z))");
            // What the last clear removed. Same columns, in the same order, as blocks.
            s.execute("CREATE TABLE IF NOT EXISTS undo (server TEXT NOT NULL, dimension TEXT NOT NULL,"
                + " x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, health TEXT, type TEXT,"
                + " group_name TEXT, time INTEGER NOT NULL, PRIMARY KEY (server, dimension, x, y, z))");
            s.execute("CREATE INDEX IF NOT EXISTS blocks_column ON blocks (server, dimension, x>>4, z>>4)");
            s.execute("CREATE TABLE IF NOT EXISTS replies (id INTEGER PRIMARY KEY, server TEXT NOT NULL,"
                + " dimension TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,"
                + " time INTEGER NOT NULL, kind TEXT NOT NULL, health TEXT, type TEXT, group_name TEXT,"
                + " line TEXT NOT NULL)");
        }
        return db;
    }

    /** With a null connection, readings are kept in memory only. */
    Store(Connection db, String server, Executor io, Executor main) {
        this.db = db;
        this.server = server;
        this.io = io;
        this.main = main;
    }

    /** The blocks in a chunk column, or null while they are still being read. */
    Map<Pos, Entry> column(String dimension, int x, int z) {
        Column key = new Column(dimension, x, z);
        Map<Pos, Entry> found = loaded.get(key);
        if (found != null) return found;
        if (db == null) return loaded.computeIfAbsent(key, k -> new HashMap<>());
        if (pending.add(key)) {
            int asked = generation;
            io.execute(() -> {
                Map<Pos, Entry> read = read(key);
                main.execute(() -> {
                    if (asked != generation) return;
                    pending.remove(key);
                    loaded.put(key, read);
                });
            });
        }
        return null;
    }

    /** Drops columns that are far away. They are read again if needed. */
    void keepOnly(String dimension, int x, int z, int radius) {
        if (db == null) return;
        loaded.keySet().removeIf(c -> !c.dimension().equals(dimension)
            || Math.abs(c.x() - x) > radius || Math.abs(c.z() - z) > radius);
    }

    Set<String> loadedGroups() {
        Set<String> names = new HashSet<>();
        for (Map<Pos, Entry> blocks : loaded.values()) {
            for (Entry entry : blocks.values()) {
                if (entry.group() != null) names.add(entry.group());
            }
        }
        return names;
    }

    void apply(String dimension, Reply reply, long now) {
        Pos pos = new Pos(reply.x(), reply.y(), reply.z());
        if (db == null) {
            Map<Pos, Entry> blocks = column(dimension, pos.x() >> 4, pos.z() >> 4);
            set(blocks, pos, next(blocks.get(pos), reply, now));
            return;
        }
        int asked = generation;
        io.execute(() -> {
            run("INSERT INTO replies (server, dimension, x, y, z, time, kind, health, type, group_name, line)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                server, dimension, pos.x(), pos.y(), pos.z(), now, reply.kind().name(),
                reply.health(), reply.type(), reply.group(), reply.line());
            // Newer news about this block: an undo must not bring the old marker back.
            run("DELETE FROM undo WHERE server = ? AND dimension = ? AND x = ? AND y = ? AND z = ?",
                server, dimension, pos.x(), pos.y(), pos.z());
            Entry entry = next(find(dimension, pos), reply, now);
            if (entry == null) {
                run("DELETE FROM blocks WHERE server = ? AND dimension = ? AND x = ? AND y = ? AND z = ?",
                    server, dimension, pos.x(), pos.y(), pos.z());
            } else {
                write(dimension, pos, entry);
            }
            main.execute(() -> {
                Map<Pos, Entry> blocks = loaded.get(new Column(dimension, pos.x() >> 4, pos.z() >> 4));
                if (asked == generation && blocks != null) set(blocks, pos, entry);
            });
        });
    }

    /**
     * Forgets every marker for this server. The reply history is kept, and undo() brings the
     * markers back. done is told on the main thread how many were removed, or -1 on failure.
     */
    void clear(IntConsumer done) {
        erase("server = ?", done, server);
    }

    /** As clear, but only the cuboid reaching rx, ry, rz blocks each way from x, y, z. */
    void clearArea(String dimension, int x, int y, int z, int rx, int ry, int rz, IntConsumer done) {
        erase("server = ? AND dimension = ? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ?",
            done, server, dimension, x - rx, x + rx, y - ry, y + ry, z - rz, z + rz);
    }

    private void erase(String where, IntConsumer done, Object... values) {
        if (db == null) {
            done.accept(-1);
            return;
        }
        io.execute(() -> {
            int found = count("SELECT count(*) FROM blocks WHERE " + where, values);
            // Nothing to remove: leave the last undo as it is.
            if (found > 0) {
                boolean ok = run("BEGIN")
                    && run("DELETE FROM undo WHERE server = ?", server)
                    && run("INSERT INTO undo SELECT * FROM blocks WHERE " + where, values)
                    && run("DELETE FROM blocks WHERE " + where, values)
                    && run("COMMIT");
                if (!ok) {
                    run("ROLLBACK");
                    found = -1;
                }
            }
            reloadThen(done, found);
        });
    }

    /** Puts back what the last clear removed, without replacing anything newer. */
    void undo(IntConsumer done) {
        if (db == null) {
            done.accept(-1);
            return;
        }
        io.execute(() -> {
            int found = count("SELECT count(*) FROM undo WHERE server = ?", server);
            if (found > 0) {
                boolean ok = run("BEGIN")
                    && run("INSERT OR IGNORE INTO blocks SELECT * FROM undo WHERE server = ?", server)
                    && run("DELETE FROM undo WHERE server = ?", server)
                    && run("COMMIT");
                if (!ok) {
                    run("ROLLBACK");
                    found = -1;
                }
            }
            reloadThen(done, found);
        });
    }

    /** Runs on io. Queued behind earlier loads and writes, so none can overwrite the result. */
    private void reloadThen(IntConsumer done, int result) {
        main.execute(() -> {
            forgetLoaded();
            done.accept(result);
        });
    }

    private void forgetLoaded() {
        generation++;
        loaded.clear();
        pending.clear();
    }

    private int count(String sql, Object... values) {
        try (PreparedStatement s = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? r.getInt(1) : 0;
            }
        } catch (SQLException e) {
            LOG.log(System.Logger.Level.ERROR, "Could not count markers", e);
            return -1;
        }
    }

    /**
     * Deletes the markers and the reply history for this server, overwriting the deleted data.
     * done is told on the main thread whether it worked.
     */
    void purge(Consumer<Boolean> done) {
        forgetLoaded();
        if (db == null) {
            done.accept(false);
            return;
        }
        io.execute(() -> {
            // secure_delete zeroes freed pages; the checkpoint then empties the write-ahead log.
            boolean ok = run("PRAGMA secure_delete=ON")
                && run("DELETE FROM blocks WHERE server = ?", server)
                && run("DELETE FROM undo WHERE server = ?", server)
                && run("DELETE FROM replies WHERE server = ?", server)
                && run("VACUUM")
                && run("PRAGMA wal_checkpoint(TRUNCATE)");
            main.execute(() -> done.accept(ok));
        });
    }

    /** What a block should show after a reply; null means nothing. */
    private static Entry next(Entry old, Reply reply, long now) {
        return switch (reply.kind()) {
            case INFO, TYPE -> new Entry(reply.health(), reply.type(), reply.group(), now);
            // Keep the older health and its age: this reply says nothing new about them.
            case GROUP -> old == null ? new Entry(null, null, reply.group(), now)
                : new Entry(old.health(), old.type(), reply.group(), old.time());
            case NO_BYPASS -> old != null ? old : new Entry(null, null, null, now);
            case NONE -> null;
        };
    }

    private static void set(Map<Pos, Entry> blocks, Pos pos, Entry entry) {
        if (entry == null) blocks.remove(pos);
        else blocks.put(pos, entry);
    }

    private Map<Pos, Entry> read(Column column) {
        Map<Pos, Entry> blocks = new HashMap<>();
        try (PreparedStatement s = db.prepareStatement("SELECT x, y, z, health, type, group_name, time FROM blocks"
            + " WHERE server = ? AND dimension = ? AND x>>4 = ? AND z>>4 = ?")) {
            s.setString(1, server);
            s.setString(2, column.dimension());
            s.setInt(3, column.x());
            s.setInt(4, column.z());
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    blocks.put(new Pos(r.getInt(1), r.getInt(2), r.getInt(3)),
                        new Entry(r.getString(4), r.getString(5), r.getString(6), r.getLong(7)));
                }
            }
        } catch (SQLException e) {
            LOG.log(System.Logger.Level.ERROR, "Could not load readings", e);
        }
        return blocks;
    }

    private Entry find(String dimension, Pos pos) {
        try (PreparedStatement s = db.prepareStatement("SELECT health, type, group_name, time FROM blocks"
            + " WHERE server = ? AND dimension = ? AND x = ? AND y = ? AND z = ?")) {
            s.setString(1, server);
            s.setString(2, dimension);
            s.setInt(3, pos.x());
            s.setInt(4, pos.y());
            s.setInt(5, pos.z());
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? new Entry(r.getString(1), r.getString(2), r.getString(3), r.getLong(4)) : null;
            }
        } catch (SQLException e) {
            LOG.log(System.Logger.Level.ERROR, "Could not read a reading", e);
            return null;
        }
    }

    private void write(String dimension, Pos pos, Entry entry) {
        run("INSERT OR REPLACE INTO blocks (server, dimension, x, y, z, health, type, group_name, time)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            server, dimension, pos.x(), pos.y(), pos.z(), entry.health(), entry.type(), entry.group(), entry.time());
    }

    private boolean run(String sql, Object... values) {
        try (PreparedStatement s = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) s.setObject(i + 1, values[i]);
            // Not executeUpdate: some PRAGMAs return a row.
            s.execute();
            return true;
        } catch (SQLException e) {
            LOG.log(System.Logger.Level.ERROR, "Could not write to the database", e);
            return false;
        }
    }
}
