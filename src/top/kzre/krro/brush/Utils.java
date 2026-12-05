package top.kzre.krro.brush;

import java.util.ArrayList;
import java.util.List;

public final class Utils {
    private Utils() {}

    @SuppressWarnings("rawtypes")
    public static List toMutableList(List list) {
        ArrayList<Object> out = new ArrayList<>(list.size());
        out.addAll(list);
        return out;
    }
}
