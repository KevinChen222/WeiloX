package android.util;

import java.util.Map;
import java.util.TreeMap;

/**
 * Minimal JVM unit-test implementation of {@link LongSparseArray} so Media3 extractors
 * (e.g. {@code MatroskaExtractor}) can execute directly in host unit tests without Android
 * runtime mocks.
 */
public class LongSparseArray<E> implements Cloneable {
    private final TreeMap<Long, E> entries = new TreeMap<>();

    public LongSparseArray() {
        this(10);
    }

    public LongSparseArray(int initialCapacity) {
    }

    @Override
    @SuppressWarnings("unchecked")
    public LongSparseArray<E> clone() {
        LongSparseArray<E> copy = new LongSparseArray<>();
        copy.entries.putAll(this.entries);
        return copy;
    }

    public E get(long key) {
        return get(key, null);
    }

    public E get(long key, E valueIfKeyNotFound) {
        return entries.containsKey(key) ? entries.get(key) : valueIfKeyNotFound;
    }

    public void delete(long key) {
        entries.remove(key);
    }

    public void remove(long key) {
        entries.remove(key);
    }

    public void removeAt(int index) {
        entries.remove(keyAt(index));
    }

    public void put(long key, E value) {
        entries.put(key, value);
    }

    public int size() {
        return entries.size();
    }

    public long keyAt(int index) {
        int i = 0;
        for (Long key : entries.keySet()) {
            if (i == index) {
                return key;
            }
            i++;
        }
        throw new ArrayIndexOutOfBoundsException(index);
    }

    public E valueAt(int index) {
        int i = 0;
        for (Map.Entry<Long, E> entry : entries.entrySet()) {
            if (i == index) {
                return entry.getValue();
            }
            i++;
        }
        throw new ArrayIndexOutOfBoundsException(index);
    }

    public void setValueAt(int index, E value) {
        entries.put(keyAt(index), value);
    }

    public int indexOfKey(long key) {
        int i = 0;
        for (Long k : entries.keySet()) {
            if (k == key) {
                return i;
            }
            i++;
        }
        return -1;
    }

    public int indexOfValue(E value) {
        int i = 0;
        for (E v : entries.values()) {
            if (v == value) {
                return i;
            }
            i++;
        }
        return -1;
    }

    public void clear() {
        entries.clear();
    }

    public void append(long key, E value) {
        entries.put(key, value);
    }
}
