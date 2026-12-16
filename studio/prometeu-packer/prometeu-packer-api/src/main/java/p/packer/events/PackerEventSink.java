package p.packer.events;

@FunctionalInterface
public interface PackerEventSink {
    void publish(PackerEvent event);
}
