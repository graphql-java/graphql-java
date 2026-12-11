package graphql.language;


import graphql.Internal;

import java.util.Iterator;
import java.util.List;

@Internal
public class AstComparator {

    private AstComparator() {

    }

    public static boolean sameValue(Value value1, Value value2) {
        if (value1 == null && value2 == null) {
            return true;
        }
        if (value1 == null) {
            return false;
        }
        if (value2 == null) {
            return false;
        }
        return isEqual(value1, value2);
    }


    public static boolean isEqual(Node node1, Node node2) {
        if (null == node1) {
            return null == node2;
        }
        if (!node1.isEqualTo(node2)) {
            return false;
        }
        if (node1 instanceof ObjectValue && node2 instanceof ObjectValue) {
            return sameObjectFields((ObjectValue) node1, (ObjectValue) node2);
        }
        return isEqual(node1.getChildren(), node2.getChildren());
    }

    /**
     * The fields of an input object literal are unordered: each field must match a distinct field
     * with the same name and an equal value, wherever it is written.
     */
    private static boolean sameObjectFields(ObjectValue value1, ObjectValue value2) {
        List<ObjectField> fields1 = value1.getObjectFields();
        List<ObjectField> fields2 = value2.getObjectFields();
        if (fields1.size() != fields2.size()) {
            return false;
        }
        boolean[] matchedFields = new boolean[fields2.size()];
        for (ObjectField field1 : fields1) {
            if (!hasMatchingField(field1, fields2, matchedFields)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasMatchingField(ObjectField field1, List<ObjectField> fields2, boolean[] matchedFields) {
        for (int i = 0; i < fields2.size(); i++) {
            if (!matchedFields[i] && isEqual(field1, fields2.get(i))) {
                matchedFields[i] = true;
                return true;
            }
        }
        return false;
    }

    public static boolean isEqual(List<Node> nodes1, List<Node> nodes2) {
        if (nodes1.size() != nodes2.size()) {
            return false;
        }
        Iterator<Node> iter1 = nodes1.iterator();
        Iterator<Node> iter2 = nodes2.iterator();
        while (iter1.hasNext()) {
            if (!isEqual(iter1.next(), iter2.next())) {
                return false;
            }
        }
        return true;
    }
}
