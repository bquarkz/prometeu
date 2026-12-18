package p.studio.ui.javafx.arenas;

import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import p.studio.api.project.EditorScene.BehaviourReferenceProperty;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.api.project.GameObjectDocument.BankOption;
import p.studio.api.project.GameObjectDocument.MemberOption;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class BankMemberPicker extends VBox {
    private final ComboBox<BankOption> bank = new ComboBox<>();
    private final ComboBox<MemberOption> member = new ComboBox<>();
    private final BehaviourReferenceProperty property;
    private final Button reset = new Button();
    private final boolean inherited;
    private final Runnable validate;
    private boolean filling;
    private boolean local;
    private BehaviourReferenceTarget target;
    private Runnable onSelection = () -> {};

    BankMemberPicker(
            PropertyKey key,
            BehaviourReferenceProperty property,
            boolean inherited,
            AppearanceContext context,
            Runnable validate) {
        super(3);
        reset.setGraphic(ArenaIcon.of("undo", context));
        this.property = property;
        this.inherited = inherited;
        this.validate = validate;
        this.target = property.value();
        this.local = property.overridden();
        var label =
                new Label(
                        property.field().labelText() == null
                                ? key.field()
                                : property.field().labelText());
        label.getStyleClass().add("arena-caption");
        label.setLabelFor(bank);
        getStyleClass().add("arena-behaviour-property");
        for (var input : List.of(bank, member)) {
            input.setMinWidth(0);
            input.setMaxWidth(Double.MAX_VALUE);
        }
        var prefix = "reference-" + key.behaviour() + "-" + key.field();
        bank.setId(prefix + "-bank");
        member.setId(prefix + "-member");
        String prompt =
                property.field().bankRoute() == p.studio.api.project.EditorScene.BankRoute.DATA
                        ? "arenas.chooseData"
                        : "arenas.chooseBank";
        bank.promptTextProperty().bind(context.settingsProperty().map(s -> context.text(prompt)));
        member.promptTextProperty()
                .bind(context.settingsProperty().map(s -> context.text("arenas.chooseMember")));
        bank.setDisable(true);
        member.setDisable(true);
        if (property.field().bankRoute() == p.studio.api.project.EditorScene.BankRoute.DATA)
            getChildren().addAll(label, bank);
        else getChildren().addAll(label, bank, member);
        if (inherited) {
            reset.setId(prefix + "-reset");
            reset.getStyleClass().add("arena-field-reset");
            reset.setAccessibleText(context.text("arenas.restoreMember"));
            reset.setDisable(!local);
            reset.setOnAction(e -> {
                target = property.inheritedValue();
                local = false;
                display();
                validate.run();
                onSelection.run();
            });
            getChildren().add(reset);
        }
        bank.valueProperty()
                .addListener((o, before, after) -> {
                    if (filling) return;
                    filling = true;
                    populateMembers(after);
                    filling = false;
                    if (property.field().bankRoute()
                                    == p.studio.api.project.EditorScene.BankRoute.DATA
                            && after != null
                            && !member.getItems().isEmpty()) select(member.getItems().getFirst());
                    else select(null);
                });
        member.valueProperty()
                .addListener((o, before, after) -> {
                    if (!filling) select(after);
                });
    }

    private void select(MemberOption value) {
        target =
                value == null
                        ? new BehaviourReferenceTarget(null)
                        : BehaviourReferenceTarget.member(bank.getValue().id(), value.id());
        local = inherited;
        reset.setDisable(!local);
        validate.run();
        onSelection.run();
    }

    void populate(List<BankOption> banks) {
        bank.getItems()
                .setAll(
                        banks.stream()
                                .filter(b -> property.field().bankRoute().family.equals(b.family()))
                                .filter(b ->
                                        property.field().bankRoute()
                                                        != p.studio.api.project.EditorScene
                                                                .BankRoute.DATA
                                                || b.members().stream()
                                                        .anyMatch(m ->
                                                                m.id().equals(
                                                                                property.field()
                                                                                        .targetType())))
                                .toList());
        bank.setDisable(false);
        display();
        onSelection.run();
    }

    void onSelection(Runnable listener) {
        onSelection = listener;
    }

    private void display() {
        filling = true;
        var selected =
                bank.getItems().stream()
                        .filter(b -> b.id().equals(target.bankId()))
                        .findFirst()
                        .orElse(null);
        bank.setValue(selected);
        populateMembers(selected);
        var selectedMember =
                member.getItems().stream()
                        .filter(m -> m.id().equals(target.memberId()))
                        .findFirst()
                        .orElse(null);
        if (target.bankId() != null && selectedMember == null) {
            if (selected == null)
                bank.setValue(
                        new BankOption(target.bankId(), target.bankId().toString(), "", List.of()));
            selectedMember =
                    new MemberOption(
                            property.field().bankRoute().route,
                            target.memberId(),
                            target.memberId());
        }
        member.setValue(selectedMember);
        reset.setDisable(!local);
        filling = false;
    }

    private void populateMembers(BankOption selected) {
        member.setValue(null);
        member.getItems()
                .setAll(
                        selected == null
                                ? List.of()
                                : selected.members().stream()
                                        .filter(m ->
                                                m.route()
                                                        .equals(property.field().bankRoute().route))
                                        .toList());
        member.setDisable(selected == null || member.getItems().isEmpty());
    }

    BehaviourReferenceTarget value() {
        return target;
    }

    List<BankOption> options() {
        return List.copyOf(bank.getItems());
    }

    boolean loaded() {
        return !bank.isDisabled();
    }

    boolean inherited() {
        return inherited;
    }

    Button takeResetButton() {
        getChildren().remove(reset);
        return reset;
    }

    void setValue(BehaviourReferenceTarget value) {
        target = value;
        local = inherited;
        display();
        validate.run();
        onSelection.run();
    }

    List<Object> selectionState() {
        return java.util.Arrays.asList(bank.getValue(), member.getValue(), target);
    }

    boolean resetRequested() {
        return property.overridden() && !local;
    }

    boolean incomplete() {
        return bank.getValue() != null && target.memberId() == null;
    }

    boolean available() {
        if (target.bankId() == null) return !incomplete();
        return bank.getItems().contains(bank.getValue())
                && member.getItems().contains(member.getValue());
    }

    boolean changed() {
        return !property.value().equals(target) || local != property.overridden();
    }
}
