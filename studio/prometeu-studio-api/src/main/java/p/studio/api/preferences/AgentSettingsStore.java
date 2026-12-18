package p.studio.api.preferences;

import p.studio.api.ai.AcpSettings;

/** Machine-local Studio agent configuration, shared by every project. IO belongs off FX. */
public interface AgentSettingsStore {
    AcpSettings load();

    void save(AcpSettings settings);
}
