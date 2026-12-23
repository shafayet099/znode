package com.shafayat.javrimulti;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** v53 architecture seam: owns Main's back-history state.
 *  Was a bare List<String> mutated at 6 sites in MainActivity
 *  via V47 statics. Same semantics (V47 pure rules), one owner,
 *  counted for self-test. Destinations: "tab" / "team:<id>". */
public final class NavigationStack {
    private List<String> stack = new ArrayList<>(
        Collections.singletonList("slots"));

    public static NavigationStack decode(String encoded) {
        NavigationStack n = new NavigationStack();
        n.stack = V47.navDecode(encoded);
        return n;
    }
    public String encode() { return V47.navEncode(stack); }
    public int depth() { return stack.size(); }
    public String top() {
        return stack.isEmpty() ? "slots" : stack.get(stack.size() - 1);
    }
    /** Rail tap: reset history to this root destination. */
    public void resetRoot(String tab) {
        V53.countNav();
        stack = new ArrayList<>();
        stack.add("slots");
        if (!"slots".equals(tab)) stack.add(tab);
    }
    public void push(String dest) {
        V53.countNav();
        stack = V47.navPush(stack, dest);
    }
    /** Back target or null = exit. Pops when a target exists. */
    public String back() {
        V53.countNav();
        String target = V47.navBack(stack);
        if (target != null) stack = V47.navPopped(stack);
        return target;
    }
}
