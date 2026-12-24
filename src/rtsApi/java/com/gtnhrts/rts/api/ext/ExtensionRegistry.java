package com.gtnhrts.rts.api.ext;

import java.util.List;

public interface ExtensionRegistry {

    <T> void contribute(Contribution<T> c);

    <T> List<Contribution<T>> contributions(ExtensionPoint<T> point);
}
