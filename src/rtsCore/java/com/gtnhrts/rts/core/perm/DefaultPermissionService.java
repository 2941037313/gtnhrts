package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Stateless authorization over an immutable policy; failures are decisions, never exceptions. */
public final class DefaultPermissionService implements PermissionService {

    private static final ModuleId AI = new ModuleId("ai");
    private static final ModuleId CORE = new ModuleId("core");
    private final PermissionPolicy policy;

    public DefaultPermissionService(PermissionPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public PermissionPolicy snapshot() {
        return policy;
    }

    @Override
    public PermissionDecision checkPlayer(PlayerCheck request) {
        Objects.requireNonNull(request, "request");
        String capability = request.capability();
        CommandOrigin origin = request.origin();
        if (!isPlayerOrigin(origin) || (origin == CommandOrigin.TEST && !policy.testOriginAllowed())) {
            return deny(PermissionCodes.ORIGIN_NOT_ALLOWED, capability, originRef(origin));
        }
        if (!request.playerId().equals(policy.localPlayerId())
                || !request.scope().equals(policy.scope())) {
            return deny(PermissionCodes.PLAYER_SCOPE_MISMATCH, capability,
                    playerRef(request.playerId()));
        }
        String ref = playerRef(policy.localPlayerId());
        if (!Capabilities.allowedForPlayer().contains(capability)) {
            return deny(PermissionCodes.CAPABILITY_NOT_DECLARED, capability, ref);
        }
        PermissionSubject subject = PermissionSubject.player(policy.localPlayerId(), policy.scope());
        Optional<CapabilityGrant> grant = policy.grantOf(subject);
        if (grant.isEmpty() || !grant.get().hasCapability(capability)) {
            return deny(PermissionCodes.NOT_GRANTED, capability, subject.ref());
        }
        return allow(capability, subject.ref());
    }

    @Override
    public PermissionDecision checkCommand(CommandCheck request) {
        Objects.requireNonNull(request, "request");
        String capability = request.capability();
        String commandName = request.commandName();
        CommandOrigin origin = request.origin();
        PermissionSubject subject;
        switch (origin) {
            case PLAYER_UI:
            case HOTKEY:
            case CHAT: {
                Optional<UUID> actor = parseUuid(request.actor());
                if (actor.isEmpty()) {
                    return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
                }
                if (!actor.get().equals(policy.localPlayerId())) {
                    return deny(PermissionCodes.PLAYER_SCOPE_MISMATCH, capability,
                            playerRef(actor.get()));
                }
                subject = PermissionSubject.player(policy.localPlayerId(), policy.scope());
                break;
            }
            case MODULE: {
                if (!request.actor().startsWith("module:")) {
                    return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
                }
                String raw = request.actor().substring("module:".length());
                ModuleId module;
                try {
                    module = new ModuleId(raw);
                } catch (IllegalArgumentException invalid) {
                    return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
                }
                if (!policy.isKnownModule(module)) {
                    return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
                }
                subject = PermissionSubject.module(module);
                break;
            }
            case AI_HTTP:
                if (!("ai".equals(request.actor()) || "http".equals(request.actor()))
                        || !policy.isKnownModule(AI)) {
                    return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
                }
                subject = PermissionSubject.module(AI);
                break;
            case RECOVERY:
                if (!"system".equals(request.actor())) {
                    return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
                }
                subject = PermissionSubject.module(CORE);
                break;
            case TEST:
                if (!policy.testOriginAllowed()) {
                    return deny(PermissionCodes.ORIGIN_NOT_ALLOWED, capability, originRef(origin));
                }
                subject = PermissionSubject.module(CORE);
                break;
            default:
                return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, originRef(origin));
        }

        String ref = subject.ref();
        if (!Capabilities.isKnown(capability)) {
            return deny(PermissionCodes.CAPABILITY_NOT_DECLARED, capability, ref);
        }
        if (subject.kind() == SubjectKind.PLAYER) {
            if (!Capabilities.allowedForPlayer().contains(capability)) {
                return deny(PermissionCodes.CAPABILITY_NOT_DECLARED, capability, ref);
            }
        } else if (origin == CommandOrigin.AI_HTTP) {
            if (!(Capabilities.COMMAND_SUBMIT.equals(capability)
                    || Capabilities.COMMAND_CONTROL.equals(capability))) {
                return deny(PermissionCodes.ORIGIN_NOT_ALLOWED, capability, ref);
            }
        } else if (origin == CommandOrigin.RECOVERY) {
            if (!Capabilities.COMMAND_CONTROL.equals(capability)
                    || !(commandName.startsWith("task.") || commandName.startsWith("recovery."))) {
                return deny(PermissionCodes.ORIGIN_NOT_ALLOWED, capability, ref);
            }
        } else if (!Capabilities.allowedForModule().contains(capability)) {
            return deny(PermissionCodes.CAPABILITY_NOT_DECLARED, capability, ref);
        }

        boolean privileged = subject.kind() == SubjectKind.PLAYER
                || (subject.kind() == SubjectKind.MODULE && "core".equals(subject.moduleId().value()));
        if (Capabilities.isAdminCommand(commandName) && !privileged) {
            return deny(PermissionCodes.ADMIN_ONLY, capability, ref);
        }
        Optional<CapabilityGrant> grant = policy.grantOf(subject);
        if (grant.isEmpty() || !grant.get().hasCapability(capability)) {
            return deny(PermissionCodes.NOT_GRANTED, capability, ref);
        }
        if (!grant.get().allowsCommand(commandName)) {
            return deny(PermissionCodes.COMMAND_NOT_ALLOWED, capability, ref);
        }
        return allow(capability, ref);
    }

    @Override
    public PermissionDecision checkModule(ModuleCheck request) {
        Objects.requireNonNull(request, "request");
        ModuleId owner = request.owner();
        String capability = request.capability();
        String namespace = request.namespace();
        String ref = moduleRef(owner);
        if (!policy.isKnownModule(owner)) {
            return deny(PermissionCodes.UNKNOWN_SUBJECT, capability, ref);
        }
        if (!Capabilities.isKnown(capability) || !Capabilities.allowedForModule().contains(capability)
                || (Capabilities.HTTP_ROUTE.equals(capability) && !"ai".equals(owner.value()))) {
            return deny(PermissionCodes.CAPABILITY_NOT_DECLARED, capability, ref);
        }
        if ((Capabilities.SECRET_READ.equals(capability) || Capabilities.DATA_NAMESPACE.equals(capability))
                && namespace.isEmpty()) {
            return deny(PermissionCodes.CAPABILITY_NOT_DECLARED, capability, ref);
        }
        if (!namespace.isEmpty() && !Capabilities.ownsNamespace(owner, namespace)) {
            return deny(PermissionCodes.NAMESPACE_NOT_OWNED, capability, ref);
        }
        Optional<CapabilityGrant> grant = policy.grantOf(PermissionSubject.module(owner));
        if (grant.isEmpty() || !grant.get().hasCapability(capability)) {
            return deny(PermissionCodes.NOT_GRANTED, capability, ref);
        }
        if (!namespace.isEmpty() && !Capabilities.namespaceCovered(grant.get().namespaces(), namespace)) {
            return deny(PermissionCodes.NOT_GRANTED, capability, ref);
        }
        return allow(capability, ref);
    }

    private PermissionDecision allow(String capability, String subjectRef) {
        return PermissionDecision.allow(capability, subjectRef, policy.revision());
    }

    private PermissionDecision deny(String code, String capability, String subjectRef) {
        return PermissionDecision.deny(code, capability, subjectRef, policy.revision());
    }

    private static boolean isPlayerOrigin(CommandOrigin origin) {
        return origin == CommandOrigin.PLAYER_UI || origin == CommandOrigin.HOTKEY
                || origin == CommandOrigin.CHAT || origin == CommandOrigin.TEST;
    }

    private static Optional<UUID> parseUuid(String text) {
        if (text == null || !text.matches(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    private static String playerRef(UUID playerId) {
        return "player:" + playerId.toString().toLowerCase(Locale.ROOT);
    }

    private static String moduleRef(ModuleId moduleId) {
        return "module:" + moduleId.value();
    }

    private static String originRef(CommandOrigin origin) {
        return "origin:" + origin.name();
    }
}
