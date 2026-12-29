package com.gtnhrts.interaction.session;

final class ImmediateDispatch {
    private ImmediateDispatch() {}

    static boolean ready(boolean idle, boolean cooling, boolean unsettled) {
        return !idle && !cooling && !unsettled;
    }
}
