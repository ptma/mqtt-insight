package com.mqttinsight.codec.bt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A struct, union or template scope value.
 * <p>As a {@link Map} it exposes the display values (enum members by symbolic name, {@code char[]}
 * members as text) which is what gets serialised, for example as JSON. Raw values are retained so
 * that expressions such as {@code switch (header.type)} keep operating on numbers.</p>
 * <p>010 Editor allows declaring several variables with the same name; those are collected into a
 * "duplicate array" where the plain name refers to the last declaration and {@code name[i]} to each
 * declaration in order.</p>
 *
 * @author ptma
 */
final class BtStructValue extends LinkedHashMap<String, Object> {

    private final Map<String, Object> raw = new LinkedHashMap<>();
    /** Members declared with {@code local}, whose display value mirrors the raw value. */
    private final Set<String> locals = new LinkedHashSet<>();
    /** Declared type of each member, used to compare values with the signedness of the field. */
    private final Map<String, BtType> types = new LinkedHashMap<>();

    /**
     * Register a member. Repeated names accumulate into a duplicate array.
     *
     * @param rawName     identifier used by expressions, always the declared name
     * @param displayName key used in the result tree, which may be a {@code name="..."} alias
     */
    @SuppressWarnings("unchecked")
    void declare(String rawName, String displayName, Object rawValue, Object displayValue) {
        if (raw.containsKey(rawName)) {
            Object existingRaw = raw.get(rawName);
            List<Object> duplicates;
            if (existingRaw instanceof Duplicates) {
                duplicates = (Duplicates) existingRaw;
            } else {
                duplicates = new Duplicates();
                duplicates.add(existingRaw);
                raw.put(rawName, duplicates);
            }
            duplicates.add(rawValue);

            Object existingDisplay = get(displayName);
            List<Object> displayList;
            if (existingDisplay instanceof List) {
                displayList = (List<Object>) existingDisplay;
            } else {
                displayList = new ArrayList<>();
                displayList.add(existingDisplay);
                put(displayName, displayList);
            }
            displayList.add(displayValue);
            return;
        }
        raw.put(rawName, rawValue);
        put(displayName, displayValue);
    }

    /** Register a member whose identifier and output key are the same. */
    void declare(String name, Object rawValue, Object displayValue) {
        declare(name, name, rawValue, displayValue);
    }

    /** Register a {@code local} variable, which has no formatted display form. */
    void declareLocal(String rawName, String displayName, Object rawValue, Object displayValue) {
        locals.add(rawName);
        declare(rawName, displayName, rawValue, displayValue);
    }

    /** Register a {@code local} variable whose identifier and output key are the same. */
    void declareLocal(String name, Object rawValue, Object displayValue) {
        declareLocal(name, name, rawValue, displayValue);
    }

    boolean hasMember(String name) {
        return raw.containsKey(name);
    }

    /** Remember the declared type of a member so comparisons can follow its signedness. */
    void declareType(String name, BtType type) {
        if (type != null) {
            types.put(name, type);
        }
    }

    /** Declared type of a member, {@code null} when it is unknown (struct arguments, for example). */
    BtType typeOf(String name) {
        return types.get(name);
    }

    /** Raw value used by expressions; for duplicate arrays this is the last declaration. */
    Object rawMember(String name) {
        Object value = raw.get(name);
        if (value instanceof Duplicates duplicates) {
            return duplicates.isEmpty() ? null : duplicates.get(duplicates.size() - 1);
        }
        return value;
    }

    /** All declarations sharing one name, or {@code null} when the member is not a duplicate array. */
    List<Object> rawDuplicates(String name) {
        Object value = raw.get(name);
        return value instanceof Duplicates ? (Duplicates) value : null;
    }

    /** Replace the raw value of a local variable without touching the display value. */
    void setRaw(String name, Object value) {
        raw.put(name, value);
    }

    /**
     * Store the value of an assignment.
     * <p>For a {@code local} variable the result tree is updated as well: a local has no formatted
     * display form, so leaving it behind would report the value it was declared with rather than the
     * one the template computed (a loop counter would always read back as 0).</p>
     */
    @SuppressWarnings("unchecked")
    void assign(String name, Object value) {
        Object existing = raw.get(name);
        if (existing instanceof Duplicates duplicates && !duplicates.isEmpty()) {
            duplicates.set(duplicates.size() - 1, value);
            Object display = get(name);
            if (display instanceof List<?> list && !list.isEmpty()) {
                ((List<Object>) list).set(list.size() - 1, value);
            }
            return;
        }
        raw.put(name, value);
        if (locals.contains(name)) {
            put(name, value);
        }
    }

    /** Snapshot of all raw members, used to resolve identifiers of enclosing scopes. */
    Map<String, Object> rawView() {
        return raw;
    }

    /** Marker list collecting duplicate declarations of the same variable name. */
    static final class Duplicates extends ArrayList<Object> {

        Duplicates() {
            super(2);
        }
    }
}
