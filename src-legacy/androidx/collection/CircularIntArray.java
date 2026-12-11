package androidx.collection;

/**
 * Minimal stand-in for androidx.collection.CircularIntArray.
 *
 * media3-exoplayer's AsynchronousMediaCodecCallback allocates one of these when
 * it opens a hardware decoder asynchronously; the real artifact is not part of
 * this build (only the media3 jars are), so ExoPlayer crashed with
 * NoClassDefFoundError the moment a codec was created. Only the handful of
 * methods that call site uses are needed, but the usual ring-buffer API is
 * implemented so nothing else can trip over it.
 */
public class CircularIntArray {

    private int[] data;
    private int head;
    private int size;

    public CircularIntArray() {
        this(16);
    }

    public CircularIntArray(int minCapacity) {
        if (minCapacity < 1) minCapacity = 1;
        data = new int[minCapacity];
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public int size() {
        return size;
    }

    public void clear() {
        head = 0;
        size = 0;
    }

    public void addLast(int value) {
        if (size == data.length) grow();
        data[(head + size) % data.length] = value;
        size++;
    }

    public void addFirst(int value) {
        if (size == data.length) grow();
        head = (head - 1 + data.length) % data.length;
        data[head] = value;
        size++;
    }

    public int popFirst() {
        if (size == 0) throw new ArrayIndexOutOfBoundsException("empty");
        int value = data[head];
        head = (head + 1) % data.length;
        size--;
        return value;
    }

    public int popLast() {
        if (size == 0) throw new ArrayIndexOutOfBoundsException("empty");
        int index = (head + size - 1) % data.length;
        size--;
        return data[index];
    }

    public int getFirst() {
        if (size == 0) throw new ArrayIndexOutOfBoundsException("empty");
        return data[head];
    }

    public int getLast() {
        if (size == 0) throw new ArrayIndexOutOfBoundsException("empty");
        return data[(head + size - 1) % data.length];
    }

    private void grow() {
        int[] next = new int[data.length * 2];
        for (int i = 0; i < size; i++) next[i] = data[(head + i) % data.length];
        data = next;
        head = 0;
    }
}