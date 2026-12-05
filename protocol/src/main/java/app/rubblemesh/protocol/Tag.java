package app.rubblemesh.protocol;

import java.util.ArrayList;
import java.util.List;

/** Triage tags derived from the profile; HQ receives these instead of the profile (SPEC §11). */
public enum Tag {
    CHILD,
    ELDERLY,
    CRITICAL_MEDICATION,
    PREGNANT,
    REDUCED_MOBILITY,
    HEARING_IMPAIRED;

    public static List<Tag> of(ProfileV1 p, int currentYear) {
        List<Tag> tags = new ArrayList<>();
        if (p.getChildren() > 0) tags.add(CHILD);
        if (Priority.isElderly(p, currentYear)) tags.add(ELDERLY);
        if (p.hasFlag(ProfileV1.MED_INSULIN) || p.hasFlag(ProfileV1.MED_CRITICAL_MEDICATION)) {
            tags.add(CRITICAL_MEDICATION);
        }
        if (p.hasFlag(ProfileV1.MED_PREGNANT)) tags.add(PREGNANT);
        if (p.hasFlag(ProfileV1.MED_REDUCED_MOBILITY)) tags.add(REDUCED_MOBILITY);
        if (p.hasFlag(ProfileV1.MED_HEARING_IMPAIRED)) tags.add(HEARING_IMPAIRED);
        return tags;
    }
}
