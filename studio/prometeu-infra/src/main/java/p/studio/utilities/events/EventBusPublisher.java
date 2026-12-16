package p.studio.utilities.events;

public interface EventBusPublisher<T extends SimpleEvent> {
    <E extends T> void publish(E event);
}
