package android.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Minimal JVM unit-test implementation of {@link SparseArray} so Media3 components
 * ({@code SampleQueue}, {@code SpannedData}, {@code FragmentedMp4Extractor}) can execute
 * directly in host unit tests without Android runtime mocks.
 */
public class SparseArray<E> implements Cloneable {
    private final TreeMap<Integer, E> entries = new TreeMap<>();

    public SparseArray() {
        this(10);
    }

    public SparseArray(int initialCapacity) {
    }

    @Override
    @SuppressWarnings("unchecked")
    public SparseArray<E> clone() {
        SparseArray<E> copy = new SparseArray<>();
        copy.entries.putAll(this.entries);
        return copy;
    }

    public boolean contains(int key) {
        return entries.containsKey(key);
    }

    public E get(int key) {
        return get(key, null);
    }

    public E get(int key, E valueIfKeyNotFound) {
        return entries.containsKey(key) ? entries.get(key) : valueIfKeyNotFound;
    }

    public void delete(int key) {
        entries.remove(key);
    }

    public void remove(int key) {
        entries.remove(key);
    }

    public void removeAt(int index) {
        int key = keyAt(index);
        entries.remove(key);
    }

    public void removeAtRange(int index, int size) {
        List<Integer> keys = new ArrayList<>(entries.keySet());
        int end = Math.min(index + size, keys.size());
        for (int i = index; i < end; i++) {
            entries.remove(keys.get(i));
        }
    }

    public void put(int key, E value) {
        entries.put(key, value);
    }

    public void set(int key, E value) {
        entries.put(key, value);
    }

    public int size() {
        return entries.size();
    }

    public int keyAt(int index) {
        int i = 0;
        for (Integer key : entries.keySet()) {
            if (i == index) {
                return key;
            }
            i++;
        }
        throw new ArrayIndexOutOfBoundsException(index);
    }

    public E valueAt(int index) {
        int i = 0;
        for (Map.Entry<Integer, E> entry : entries.entrySet()) {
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

    public int indexOfKey(int key) {
        int i = 0;
        for (Integer k : entries.keySet()) {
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

    public void append(int key, E value) {
        entries.put(key, value);
    }
}
