package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.ui.PageId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Page catalog. Only the six fixed pages and well-formed rts.module.page ids are accepted. */
public final class PageRegistry {
    public static final Set<String> FIXED_PAGES = Set.of("home", "tasks", "recipe", "storage", "build", "settings");
    private static final Pattern RUNTIME_PAGE = Pattern.compile("rts\\.[a-z0-9_-]+\\.[a-z0-9_.-]+");
    private final Map<PageId, PageDescriptor> pages = new LinkedHashMap<>();

    public static boolean isValidPageId(String value) {
        if (value == null || value.isEmpty() || value.length() > 64) return false;
        return FIXED_PAGES.contains(value) || RUNTIME_PAGE.matcher(value).matches();
    }

    public boolean register(PageDescriptor descriptor) {
        if (descriptor == null || !isValidPageId(descriptor.page().value()) || pages.containsKey(descriptor.page())) return false;
        pages.put(descriptor.page(), descriptor);
        return true;
    }

    public Optional<PageDescriptor> find(PageId page) {
        return page == null ? Optional.empty() : Optional.ofNullable(pages.get(page));
    }

    public List<PageDescriptor> all() {
        List<PageDescriptor> result = new ArrayList<>(pages.values());
        result.sort(Comparator.comparingInt(PageDescriptor::order).thenComparing(d -> d.page().value()));
        return List.copyOf(result);
    }

    public Optional<PageId> defaultPage() {
        return pages.values().stream().filter(PageDescriptor::defaultPage).map(PageDescriptor::page).findFirst();
    }
}
