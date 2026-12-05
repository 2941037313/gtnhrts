package com.gtnhrts.baritone.pathing;

import java.util.Arrays;

/**
 * 1-indexed binary min-heap open set ported directly from Baritone for fast O(log N) insert/update/pop.
 */
public final class BinaryHeapOpenSet {
    private static final int INITIAL_CAPACITY = 1024;

    private PathNode[] array;
    private int size;

    public BinaryHeapOpenSet() {
        this(INITIAL_CAPACITY);
    }

    public BinaryHeapOpenSet(int initialCapacity) {
        this.size = 0;
        this.array = new PathNode[Math.max(16, initialCapacity)];
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public void insert(PathNode value) {
        if (size >= array.length - 1) {
            array = Arrays.copyOf(array, array.length << 1);
        }
        size++;
        value.heapPosition = size;
        array[size] = value;
        update(value);
    }

    public void update(PathNode val) {
        int index = val.heapPosition;
        double cost = val.combinedCost;
        while (index > 1) {
            int parentInd = index >>> 1;
            PathNode parentNode = array[parentInd];
            if (parentNode.combinedCost <= cost) {
                break;
            }
            array[index] = parentNode;
            parentNode.heapPosition = index;
            index = parentInd;
        }
        array[index] = val;
        val.heapPosition = index;
    }

    public PathNode removeLowest() {
        if (size == 0) {
            throw new IllegalStateException("Open set is empty");
        }
        PathNode result = array[1];
        PathNode val = array[size];
        array[size] = null;
        size--;
        result.heapPosition = -1;
        if (size == 0) {
            return result;
        }
        int index = 1;
        int smallerChild = 2;
        double cost = val.combinedCost;
        while (smallerChild <= size) {
            PathNode smallerChildNode = array[smallerChild];
            double smallerChildCost = smallerChildNode.combinedCost;
            if (smallerChild < size) {
                PathNode rightChildNode = array[smallerChild + 1];
                double rightChildCost = rightChildNode.combinedCost;
                if (smallerChildCost > rightChildCost) {
                    smallerChild++;
                    smallerChildCost = rightChildCost;
                    smallerChildNode = rightChildNode;
                }
            }
            if (cost <= smallerChildCost) {
                break;
            }
            array[index] = smallerChildNode;
            smallerChildNode.heapPosition = index;
            index = smallerChild;
            smallerChild <<= 1;
        }
        array[index] = val;
        val.heapPosition = index;
        return result;
    }
}
