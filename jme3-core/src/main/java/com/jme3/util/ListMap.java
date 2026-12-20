/*
 * Copyright (c) 2009-2021 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.util;

import java.io.Serializable;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.util.*;
import java.util.Map.Entry;

/**
 * Implementation of a Map that favors iteration speed rather than
 * get/put speed.
 *
 * @author Kirill Vainer
 */
public final class ListMap<K, V> extends AbstractMap<K, V> implements Cloneable, Serializable {

    private static final long serialVersionUID = 4696182688754237293L;
    private transient long contentRevision;
    private transient boolean exposedMutableView;
    private transient boolean exposedEntries;
    private transient HashMap<K, InputBinding<V>> mappingChanges;
    private transient ChangeTracker inputChanges;

    /**
     * Returns a mapping revision, or a negative value after a mutable collection
     * view has escaped or after Java deserialization. Values mutated in place do
     * not change this revision.
     * Compare revisions only on the same map, on its owning thread; this class
     * does not provide synchronization. Negative values require ordinary lookup.
     *
     * <pre>{@code
     * // 第一步：记录映射版本；数值对象自身的变化需另外检查。
     * long revision = map.getContentRevision();
     * // 第二步：版本相同且非负时，才可复用之前保存的键值对应关系。
     * boolean reusable = revision >= 0 && revision == map.getContentRevision();
     * // 第三步：暴露 values/keySet/entrySet 后回退到普通查找，不能再跳过检查。
     * }</pre>
     *
     * @return mapping revision, or a negative value when tracking is unavailable
     */
    public long getContentRevision() {
        return exposedMutableView ? -1 : contentRevision;
    }

    /**
     * Observes changes to one key's value identity or presence through map methods.
     * Notifications only invalidate dependent records; they must not rebuild them
     * or modify this map. Use on the owning thread and remove listeners when done.
     * In-place value edits require notifyValueChanged(). This tracker is insufficient
     * after a mutable view escapes: require {@link #getContentRevision()} >= 0.
     * Clones and deserialized maps never inherit these subscriptions.
     *
     * <pre>{@code
     * // 第一步：订阅绘制记录实际依赖的参数名；回调只设置统一 dirty。
     * ChangeTracker binding = parameters.getMappingChangeTracker("Color");
     * Runnable invalidate = () -> draw.markDirty();
     * binding.addListener(invalidate);
     * // 第二步：put/remove/clear 自动通知；无关名称的临时绑定不会触发此回调。
     * parameters.put("Color", replacement);
     * boolean tracked = parameters.getContentRevision() >= 0;
     * // 第三步：销毁缓存时解除订阅；若 tracked 为 false，使用兼容查找。
     * binding.removeListener(invalidate);
     * }</pre>
     *
     * @param key key whose binding is observed, whether present or absent
     * @return this map's stable notification source for the key
     */
    public ChangeTracker getMappingChangeTracker(K key) {
        return getInputBinding(key).getChanges();
    }

    /**
     * Returns a stable owner-thread slot updated by put/remove/clear, including
     * removal followed by reinsertion. Prepare this slot once, then read it when
     * its notification marks the consumer dirty; no repeated key lookup is needed.
     * This is a live CPU binding, not a frozen value or a GPU resource lease.
     * Once {@link #getContentRevision()} is negative, mutable views may bypass
     * the slot: use ordinary map lookup instead. Clones have independent slots.
     *
     * <pre>{@code
     * // 第一步：准备缓存时取得槽并订阅；只在创建记录时查找参数名。
     * ListMap.InputBinding<MatParam> binding = parameters.getInputBinding("Color");
     * Runnable invalidate = () -> draw.markDirty();
     * binding.getChanges().addListener(invalidate);
     * // 第二步：setter 更新槽；消费已通知的变化，不再重复按名字查表。
     * parameters.put("Color", replacement);
     * MatParam current = parameters.getContentRevision() >= 0
     *         ? binding.getValue() : parameters.get("Color");
     * // 第三步：销毁记录时解除订阅；取出的值仍须遵守所属线程规则。
     * binding.getChanges().removeListener(invalidate);
     * }</pre>
     *
     * @param key binding to observe, whether present or absent
     * @return this map's stable slot for the key
     */
    public InputBinding<V> getInputBinding(K key) {
        if (mappingChanges == null) {
            mappingChanges = new HashMap<>();
        }
        InputBinding<V> binding = mappingChanges.get(key);
        if (binding == null) {
            binding = new InputBinding<>(backingMap.get(key), backingMap.containsKey(key));
            mappingChanges.put(key, binding);
        }
        return binding;
    }

    /** Read-only notification slot; valid only while its map has tracked inputs. */
    public static final class InputBinding<V> {
        private final ChangeTracker changes = new ChangeTracker();
        private V value;
        private boolean present;

        private InputBinding(V value, boolean present) {
            this.value = value;
            this.present = present;
        }

        /** @return current value, or null for an absent or null-valued entry */
        public V getValue() {
            return value;
        }

        /** @return whether the key is present, including a null-valued entry */
        public boolean isPresent() {
            return present;
        }

        /** @return the same source as getMappingChangeTracker for this key */
        public ChangeTracker getChanges() {
            return changes;
        }
    }

    /**
     * Publishes an in-place value edit to this key's existing notification source.
     * The mapping revision is unchanged because its value identity did not change.
     * Call only after an owned value has been updated on the map's owning thread.
     * No tracker is allocated when the key has no subscribers.
     * <pre>{@code
     * // 第一步：准备时订阅键；第二步：修改其值的内容后主动发布。
     * ChangeTracker changes = map.getMappingChangeTracker("Color");
     * java.util.concurrent.atomic.AtomicBoolean dirty = new java.util.concurrent.atomic.AtomicBoolean();
     * Runnable invalidate = () -> dirty.set(true);
     * changes.addListener(invalidate);
     * updateOwnedValue(map.get("Color"));
     * map.notifyValueChanged("Color");
     * // 第三步：不再使用缓存时解除订阅。
     * changes.removeListener(invalidate);
     * }</pre>
     * @param key key whose value contents changed
     */
    public void notifyValueChanged(K key) {
        notifyInputsChanged();
        if (mappingChanges != null) {
            InputBinding<V> binding = mappingChanges.get(key);
            if (binding != null) {
                binding.changes.invalidate();
            }
        }
    }

    /**
     * Observes mapping/value publications and mutable-view escape as one source.
     * The owner thread may coalesce callbacks until consumers acknowledge them.
     * A negative content revision still requires the legacy mutable-view path.
     * Clones and deserialized maps do not copy this tracker.
     * <pre>{@code
     * // 第一步：订阅聚合失效；回调只标记缓存 dirty，不在 setter 内重建。
     * ChangeTracker changes = map.getInputChangeTracker();
     * Runnable invalidate = () -> cache.markDirty();
     * changes.addListener(invalidate);
     * // 第二步：put/remove/clear 与 notifyValueChanged 主动发布变更。
     * map.put("Color", replacement);
     * // 第三步：消费最新输入后确认；暴露可变视图时不能继续走快速路径。
     * boolean tracked = map.getContentRevision() >= 0;
     * changes.acknowledge();
     * changes.removeListener(invalidate);
     * }</pre>
     * @return owner-thread aggregate notifications
     */
    public ChangeTracker getInputChangeTracker() {
        if (inputChanges == null) {
            inputChanges = new ChangeTracker();
        }
        return inputChanges;
    }



    private void notifyInputsChanged() {
        if (inputChanges != null) {
            inputChanges.invalidateCoalesced();
        }
    }

    /**
     * Owner-thread binding revision for consumers that also compare the size.
     * Key and value views can remove mappings but cannot replace or add them.
     * Once entries escape, setValue can replace bindings without changing size.
     * <pre>{@code
     * // 第一步：记录映射版本和元素数量。仅遍历 values 不会使这对数据失效。
     * long version = map.getBindingRevision();
     * int size = map.size();
     * // 第二步：两者都一致时复用绑定。负版本表示必须重新查询。
     * boolean reuse = version >= 0 && version == map.getBindingRevision() && size == map.size();
     * // 第三步：重新查询后保存新版本和数量。值对象内部的修改需单独跟踪。
     * }</pre>
     * @return revision to pair with size, or a negative value for untracked replacements
     */
    public long getBindingRevision() {
        return exposedEntries ? -1 : contentRevision;
    }

    private void exposeMutableView() {
        if (!exposedMutableView) {
            exposedMutableView = true;
            notifyInputsChanged();
        }
    }

    private void notifyMappingChanged(Object key, V value, boolean present) {
        InputBinding<V> binding = mappingChanges == null ? null : mappingChanges.get(key);
        if (binding != null) {
            binding.value = value;
            binding.present = present;
        }
        notifyInputsChanged();
        if (binding != null) {
            binding.changes.invalidate();
        }
    }

    private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
        input.defaultReadObject();
        exposedEntries = true;
        exposedMutableView = true;
    }

    private static final class ListMapEntry<K, V> implements Map.Entry<K, V>, Cloneable {

        private final K key;
        private V value;

        public ListMapEntry(K key, V value){
            this.key = key;
            this.value = value;
        }

        @Override
        public K getKey() {
            return key;
        }

        @Override
        public V getValue() {
            return value;
        }

        @Override
        public V setValue(V v) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ListMapEntry<K, V> clone(){
            return new ListMapEntry<K, V>(key, value);
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean equals(Object obj) {
            if (obj == null) {
                return false;
            }
            if (getClass() != obj.getClass()) {
                return false;
            }
            final ListMapEntry<K, V> other = (ListMapEntry<K, V>) obj;
            if (this.key != other.key && (this.key == null || !this.key.equals(other.key))) {
                return false;
            }
            if (this.value != other.value && (this.value == null || !this.value.equals(other.value))) {
                return false;
            }
            return true;
        }

        @Override
        public int hashCode() {
            return (this.key != null ? this.key.hashCode() : 0) ^
                   (this.value != null ? this.value.hashCode() : 0);
        }
    }
    
    private final HashMap<K, V> backingMap;
    private ListMapEntry<K, V>[] entries;
    
//    private final ArrayList<ListMapEntry<K,V>> entries;

    @SuppressWarnings("unchecked")
    public ListMap(){
        entries = new ListMapEntry[4];
        backingMap = new HashMap<K, V>(4);
//       entries = new ArrayList<ListMapEntry<K,V>>();
    }

    @SuppressWarnings("unchecked")
    public ListMap(int initialCapacity){
        entries = new ListMapEntry[initialCapacity];
        backingMap = new HashMap<K, V>(initialCapacity);
//        entries = new ArrayList<ListMapEntry<K, V>>(initialCapacity);
    }

    @SuppressWarnings("unchecked")
    public ListMap(Map<? extends K, ? extends V> map){
        entries = new ListMapEntry[map.size()];
        backingMap = new HashMap<K, V>(map.size());
//        entries = new ArrayList<ListMapEntry<K, V>>(map.size());
        putAll(map);
    }

    @Override
    public int size() {
//        return entries.size();
        return backingMap.size();
    }

    public Entry<K, V> getEntry(int index){
//        return entries.get(index);
        return entries[index];
    }

    public V getValue(int index){
//        return entries.get(index).value;
        return entries[index].value;
    }

    public K getKey(int index){
//        return entries.get(index).key;
        return entries[index].key;
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    private static boolean keyEq(Object keyA, Object keyB){
        return keyA.hashCode() == keyB.hashCode() ? (keyA == keyB) || keyA.equals(keyB) : false;
    }
//
//    private static boolean valEq(Object a, Object b){
//        return a == null ? (b == null) : a.equals(b);
//    }

    @Override
    public boolean containsKey(Object key) {
        return backingMap.containsKey(key); 
//        if (key == null)
//            throw new IllegalArgumentException();
//
//        for (int i = 0; i < entries.size(); i++){
//            ListMapEntry<K,V> entry = entries.get(i);
//            if (keyEq(entry.key, key))
//                return true;
//        }
//        return false;
    }

    @Override
    public boolean containsValue(Object value) {
        return backingMap.containsValue(value); 
//        for (int i = 0; i < entries.size(); i++){
//            if (valEq(entries.get(i).value, value))
//                return true;
//        }
//        return false;
    }

    @Override
    public V get(Object key) {
        return backingMap.get(key); 
//        if (key == null)
//            throw new IllegalArgumentException();
//
//        for (int i = 0; i < entries.size(); i++){
//            ListMapEntry<K,V> entry = entries.get(i);
//            if (keyEq(entry.key, key))
//                return entry.value;
//        }
//        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public V put(K key, V value) {
        contentRevision++;
        boolean present = backingMap.containsKey(key);
        if (present){
            // set the value on the entry
            int size = size();
            for (int i = 0; i < size; i++){
                ListMapEntry<K, V> entry = entries[i];
                if (keyEq(entry.key, key)){
                    entry.value = value;
                    break;
                }
            }
        }else{
            int size = size();
            // expand list as necessary
            if (size == entries.length){
                ListMapEntry<K, V>[] tmpEntries = entries;
                entries = new ListMapEntry[size * 2];
                System.arraycopy(tmpEntries, 0, entries, 0, size);
            }
            entries[size] = new ListMapEntry<K, V>(key, value);
        }
        V previous = backingMap.put(key, value);
        if (!present || previous != value) {
            notifyMappingChanged(key, value, true);
        }
        return previous;
//        if (key == null)
//            throw new IllegalArgumentException();
//
//        // check if entry exists, if yes, overwrite it with new value
//        for (int i = 0; i < entries.size(); i++){
//            ListMapEntry<K,V> entry = entries.get(i);
//            if (keyEq(entry.key, key)){
//                V prevValue = entry.value;
//                entry.value = value;
//                return prevValue;
//            }
//        }
//        
//        // add a new entry
//        entries.add(new ListMapEntry<K, V>(key, value));
//        return null;
    }

    @Override
    public V remove(Object key) {
        contentRevision++;
        int previousSize = backingMap.size();
        V element = backingMap.remove(key);
        boolean present = backingMap.size() != previousSize;
        if (present){
            // find removed element
            int size = size() + 1; // includes removed element
            int removedIndex = -1;
            for (int i = 0; i < size; i++){
                ListMapEntry<K, V> entry = entries[i];
                if (keyEq(entry.key, key)){
                    removedIndex = i;
                    break;
                }
            }
            assert removedIndex >= 0;
            
            size--;
            System.arraycopy(entries, removedIndex + 1, entries, removedIndex, size - removedIndex);
            entries[size] = null;
        }
        if (present) {
            notifyMappingChanged(key, null, false);
        }
        return element;
//        if (key == null)
//            throw new IllegalArgumentException();
//
//        for (int i = 0; i < entries.size(); i++){
//            ListMapEntry<K,V> entry = entries.get(i);
//            if (keyEq(entry.key, key)){
//                return entries.remove(i).value;
//            }
//        }
//        return null;
    }

    @Override
    public void putAll(Map<? extends K, ? extends V> map) {
        for (Entry<? extends K, ? extends V> entry : map.entrySet()){
            put(entry.getKey(), entry.getValue());
        }
        
        
//        if (map instanceof ListMap){
//            ListMap<K, V> listMap = (ListMap<K, V>) map;
//            ArrayList<ListMapEntry<K, V>> otherEntries = listMap.entries;
//            for (int i = 0; i < otherEntries.size(); i++){
//                ListMapEntry<K, V> entry = otherEntries.get(i);
//                put(entry.key, entry.value);
//            }
//        }else{
//            for (Map.Entry<? extends K, ? extends V> entry : map.entrySet()){
//                put(entry.getKey(), entry.getValue());
//            }
//        }
    }

    @Override
    public void clear() {
        contentRevision++;
        int previousSize = size();
        backingMap.clear();
        if (previousSize != 0) {
            notifyInputsChanged();
        }
        if (mappingChanges != null) {
            for (int i = 0; i < previousSize; i++) {
                notifyMappingChanged(entries[i].key, null, false);
            }
        }
//        entries.clear();
    }

    @Override
    public ListMap<K, V> clone(){
        ListMap<K, V> clone = new ListMap<>(size());
        clone.putAll(this);
        return clone;
    }

    @Override
    public Set<K> keySet() {
        exposeMutableView();
        return backingMap.keySet();
//        HashSet<K> keys = new HashSet<K>();
//        for (int i = 0; i < entries.size(); i++){
//            ListMapEntry<K,V> entry = entries.get(i);
//            keys.add(entry.key);
//        }
//        return keys;
    }

    @Override
    public Collection<V> values() {
        exposeMutableView();
        return backingMap.values();
//        ArrayList<V> values = new ArrayList<V>();
//        for (int i = 0; i < entries.size(); i++){
//            ListMapEntry<K,V> entry = entries.get(i);
//            values.add(entry.value);
//        }
//        return values;
    }

    /** Visits entries without exposing a mutable collection view. */
    @Override
    public void forEach(java.util.function.BiConsumer<? super K, ? super V> action) {
        backingMap.forEach(action);
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        exposedEntries = true;
        exposeMutableView();
        return backingMap.entrySet();
//        HashSet<Entry<K, V>> entrySet = new HashSet<Entry<K, V>>();
//        entrySet.addAll(entries);
//        return entrySet;
    }

}
