package ctioverlay;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One Citadel reply about a block. Fields the reply does not carry are null. */
public record Reply(Kind kind, int x, int y, int z, String health, String type, String group, String line) {
    public enum Kind {
        /** /cti on a reinforced block. */
        INFO,
        /** The block has no reinforcement. */
        NONE,
        /** /ctr: now, or already, on this group. */
        GROUP,
        /** /ctr: reinforcement material changed. */
        TYPE,
        /** /ctr: reinforced by something you cannot bypass. */
        NO_BYPASS
    }

    private static final Pattern OWN = Pattern.compile("^Reinforced at (.+?) health with (.+?) on (\\S+)(.*)$");
    private static final Pattern OTHER = Pattern.compile("^Reinforced at (.+?) health with (.+?)( \\(Decayed.*\\))?$");
    private static final Pattern GROUP = Pattern.compile("^(?:Updated group to|This reinforcement is already on) (\\S+)$");
    private static final Pattern TYPE = Pattern.compile("^Updated reinforcement to (\\S+) on (\\S+)$");
    private static final Pattern LOCATION = Pattern.compile("^Location: (-?\\d+) (-?\\d+) (-?\\d+)$");

    /** Returns null for anything that is not a recognised block reply. */
    public static Reply parse(String message, String hover) {
        if (message == null || hover == null) return null;
        Matcher at = LOCATION.matcher(hover);
        if (!at.matches()) return null;
        int x = Integer.parseInt(at.group(1)), y = Integer.parseInt(at.group(2)), z = Integer.parseInt(at.group(3));
        String line = message.split("\n", 2)[0].trim();

        switch (line) {
            case "Not reinforced", "You need to hold a valid reinforcement material to reinforce a new block":
                return new Reply(Kind.NONE, x, y, z, null, null, null, line);
            case "You do not have permission to bypass this reinforcement":
                return new Reply(Kind.NO_BYPASS, x, y, z, null, null, null, line);
            default:
        }
        Matcher m = OWN.matcher(line);
        if (m.matches()) return new Reply(Kind.INFO, x, y, z, m.group(1), m.group(2), m.group(3), line);
        m = OTHER.matcher(line);
        if (m.matches()) return new Reply(Kind.INFO, x, y, z, m.group(1), m.group(2), null, line);
        m = GROUP.matcher(line);
        if (m.matches()) return new Reply(Kind.GROUP, x, y, z, null, null, m.group(1), line);
        m = TYPE.matcher(line);
        // Citadel restores full health when the material changes.
        if (m.matches()) return new Reply(Kind.TYPE, x, y, z, "100%", m.group(1), m.group(2), line);
        return null;
    }
}
