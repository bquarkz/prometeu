package p.studio.app.assets;

import java.util.List;
import p.assets.AssetNamespace;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.AssetAuthoringService;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.SoundBanks;
import p.studio.api.automation.ProjectAccess;
import p.studio.api.session.ProjectSession;

public final class ProjectSoundBanks implements SoundBanks {
    private final ProjectAccess access;
    private final ProjectSession session;
    private final PackerWorkspaceService packer;
    private final PackerProjectContext project;

    private final ProjectBankRemoval removal;

    @Override
    public List<String> dependencies(AssetReference reference) {
        return removal.dependencies(reference);
    }

    @Override
    public void deleteBank(AssetReference reference) {
        removal.deleteBank(reference);
    }

    public ProjectSoundBanks(
            ProjectSession session,
            PackerWorkspaceService packer,
            ProjectAccess access,
            AssetAuthoringService authoring) {
        removal = new ProjectBankRemoval(session, authoring, AssetFamily.SOUND_BANK);
        this.access = access;
        this.session = session;
        this.packer = packer;
        var ref = session.projectReference();
        project = new PackerProjectContext(ref.name(), ref.rootPath());
    }

    private p.studio.api.automation.ManualLease manual() {
        if (session.automation().snapshot().closed())
            throw new IllegalStateException("Project closed");
        return access.enterManual(project.rootPath());
    }

    public List<Bank> list() {
        try (var lease = manual()) {
            return banks(packer.soundBankHeaders(project));
        }
    }

    public Contents contents(String bankId) {
        try (var lease = manual()) {
            var content = packer.soundContents(project, bankId);
            var layers =
                    content.layers().stream()
                            .map(row ->
                                    new Layer(
                                            row.id(),
                                            row.publicName(),
                                            row.index(),
                                            row.sourceId(),
                                            row.path(),
                                            row.codec(),
                                            row.loopStart(),
                                            row.loopEnd()))
                            .toList();
            return new Contents(layers, content.decodedBytes());
        }
    }

    @Override
    public void reorder(String bankId, List<String> expectedOrder, List<String> order) {
        try (var lease = manual()) {
            packer.reorderSoundSamples(project, bankId, expectedOrder, order);
        }
    }

    public void setIncluded(String bankId, String sampleId, boolean included) {
        try (var lease = manual()) {
            packer.setSoundSampleIncluded(project, bankId, sampleId, included);
        }
    }

    public Choices choices(String sourceId) {
        try (var lease = manual()) {
            var choices = packer.soundBankChoices(project, sourceId);
            return new Choices(banks(choices.destinations()), banks(choices.uses()));
        }
    }

    private static List<Bank> banks(List<PackerWorkspaceService.SoundDestination> rows) {
        return rows.stream()
                .map(row ->
                        new Bank(
                                row.uuid(),
                                row.relativeRoot(),
                                row.included(),
                                row.preload(),
                                row.music()))
                .toList();
    }

    public void create(String address, String sourceId) {
        String folder = AssetNamespace.SOUND_BANK.authoringFolder(address);
        try (var lease = manual()) {
            BankAddressAvailability.check(
                    project.rootPath(), AssetNamespace.SOUND_BANK, folder, null);
            packer.createSoundBank(project, folder, sourceId);
        }
    }

    public void append(String bankId, String sourceId) {
        try (var lease = manual()) {
            packer.appendSoundSample(project, bankId, sourceId);
        }
    }
}
