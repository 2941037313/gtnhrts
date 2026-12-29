package com.rtsforeman.legacy.building.maintenance;

/**
 * 对某个维护目标的一次不可变观测快照（纯数据，无 Minecraft 类型）。
 *
 * <p>三值布尔约定：{@code null} = 还没看过 / 读数不可信 / 不适用；{@code TRUE} / {@code FALSE} 才是事实。
 * 规则层对 {@code null} 一律保守处理：不会据此得到 {@code OK}，也不会据此发起维修。</p>
 */
public final class MaintenanceObservation {
    /** 目标格子的“在不在”：未加载 / 原样在 / 空缺 / 换成了别的东西。 */
    public enum Presence {
        UNLOADED,
        PRESENT,
        MISSING,
        REPLACED
    }

    public final String targetId;
    public final long sampledAt;
    public final Presence presence;

    /** 现读的方块/TE 身份是否仍与目标期望的 stationType/machineId/metaTileId 相符。 */
    public final Boolean identityMatches;
    /** 现读的 StationRegistry / StorageAccessConfig 是否仍准入该站点。 */
    public final Boolean stationPermitted;
    /** 目录里是否还有对应设备（仅影响“能不能自动重建”，不影响是否健康）。 */
    public final Boolean deviceSupported;
    /** 是否是需要深层控制器读数的 GT 多方块；{@code null} = 还不知道。 */
    public final Boolean multiblock;

    /** 以下四项来自深层探测（开控制器窗口后的同步读数）。 */
    public final Boolean controllerSynced;
    public final Integer controllerErrors;
    /** GtMachineInspector.doesMultiblockNeedMaintenance(...) 的返回值；null = 未确认。 */
    public final Boolean maintenanceConfirmed;
    public final Boolean hatchPresent;
    public final Boolean hatchPermitted;
    /** 控制器 GUI 的 powerSwitch 同步值（false = 被软锤关掉）。 */
    public final Boolean powerSwitchOn;

    public final Boolean active;
    /** WorldStation.isUnderpowered()（目前只对蒸汽机有效）。 */
    public final Boolean underpowered;
    /** S4 预算 / 供电工单给出的“疑似缺电”；没有 S4 时可留 null。 */
    public final Boolean powerSuspect;
    public final Boolean hasInputs;
    public final Boolean outputBlocked;
    public final Long storedEu;
    public final Long euCapacity;

    /** 维修工具是否在身上可用（工具箱必须带非空 NBT，由观察者负责判定）。 */
    public final Boolean toolboxInInventory;
    public final Boolean ductTapeInInventory;
    /** 开机用的软锤是否在身上。 */
    public final Boolean malletInInventory;
    public final Boolean toolboxInStorage;
    public final Boolean ductTapeInStorage;
    public final Boolean malletInStorage;

    private MaintenanceObservation(Builder b) {
        this.targetId = b.targetId;
        this.sampledAt = b.sampledAt;
        this.presence = b.presence;
        this.identityMatches = b.identityMatches;
        this.stationPermitted = b.stationPermitted;
        this.deviceSupported = b.deviceSupported;
        this.multiblock = b.multiblock;
        this.controllerSynced = b.controllerSynced;
        this.controllerErrors = b.controllerErrors;
        this.maintenanceConfirmed = b.maintenanceConfirmed;
        this.hatchPresent = b.hatchPresent;
        this.hatchPermitted = b.hatchPermitted;
        this.powerSwitchOn = b.powerSwitchOn;
        this.active = b.active;
        this.underpowered = b.underpowered;
        this.powerSuspect = b.powerSuspect;
        this.hasInputs = b.hasInputs;
        this.outputBlocked = b.outputBlocked;
        this.storedEu = b.storedEu;
        this.euCapacity = b.euCapacity;
        this.toolboxInInventory = b.toolboxInInventory;
        this.ductTapeInInventory = b.ductTapeInInventory;
        this.malletInInventory = b.malletInInventory;
        this.toolboxInStorage = b.toolboxInStorage;
        this.ductTapeInStorage = b.ductTapeInStorage;
        this.malletInStorage = b.malletInStorage;
    }

    public static Builder builder(String targetId, long sampledAt, Presence presence) {
        return new Builder(targetId, sampledAt, presence);
    }

    /** 区块未加载的观测：只有这些字段有意义。 */
    public static MaintenanceObservation unloaded(String targetId, long sampledAt) {
        return builder(targetId, sampledAt, Presence.UNLOADED).build();
    }

    /** 复制一份可继续修改的构建器（用于把深层探测拿到的控制器读数合并进浅层观测）。 */
    public Builder toBuilder() {
        return builder(this.targetId, this.sampledAt, this.presence)
                .identityMatches(this.identityMatches)
                .stationPermitted(this.stationPermitted)
                .deviceSupported(this.deviceSupported)
                .multiblock(this.multiblock)
                .controllerSynced(this.controllerSynced)
                .controllerErrors(this.controllerErrors)
                .maintenanceConfirmed(this.maintenanceConfirmed)
                .hatchPresent(this.hatchPresent)
                .hatchPermitted(this.hatchPermitted)
                .powerSwitchOn(this.powerSwitchOn)
                .active(this.active)
                .underpowered(this.underpowered)
                .powerSuspect(this.powerSuspect)
                .hasInputs(this.hasInputs)
                .outputBlocked(this.outputBlocked)
                .storedEu(this.storedEu)
                .euCapacity(this.euCapacity)
                .toolboxInInventory(this.toolboxInInventory)
                .ductTapeInInventory(this.ductTapeInInventory)
                .malletInInventory(this.malletInInventory)
                .toolboxInStorage(this.toolboxInStorage)
                .ductTapeInStorage(this.ductTapeInStorage)
                .malletInStorage(this.malletInStorage);
    }

    /** 可复用的构建器（所有字段默认 null，即“未观测”）。 */
    public static final class Builder {
        private final String targetId;
        private final long sampledAt;
        private final Presence presence;
        private Boolean identityMatches;
        private Boolean stationPermitted;
        private Boolean deviceSupported;
        private Boolean multiblock;
        private Boolean controllerSynced;
        private Integer controllerErrors;
        private Boolean maintenanceConfirmed;
        private Boolean hatchPresent;
        private Boolean hatchPermitted;
        private Boolean powerSwitchOn;
        private Boolean active;
        private Boolean underpowered;
        private Boolean powerSuspect;
        private Boolean hasInputs;
        private Boolean outputBlocked;
        private Long storedEu;
        private Long euCapacity;
        private Boolean toolboxInInventory;
        private Boolean ductTapeInInventory;
        private Boolean malletInInventory;
        private Boolean toolboxInStorage;
        private Boolean ductTapeInStorage;
        private Boolean malletInStorage;

        private Builder(String targetId, long sampledAt, Presence presence) {
            this.targetId = targetId;
            this.sampledAt = sampledAt;
            this.presence = presence;
        }

        public Builder identityMatches(Boolean v) { this.identityMatches = v; return this; }
        public Builder stationPermitted(Boolean v) { this.stationPermitted = v; return this; }
        public Builder deviceSupported(Boolean v) { this.deviceSupported = v; return this; }
        public Builder multiblock(Boolean v) { this.multiblock = v; return this; }
        public Builder controllerSynced(Boolean v) { this.controllerSynced = v; return this; }
        public Builder controllerErrors(Integer v) { this.controllerErrors = v; return this; }
        public Builder maintenanceConfirmed(Boolean v) { this.maintenanceConfirmed = v; return this; }
        public Builder hatchPresent(Boolean v) { this.hatchPresent = v; return this; }
        public Builder hatchPermitted(Boolean v) { this.hatchPermitted = v; return this; }
        public Builder powerSwitchOn(Boolean v) { this.powerSwitchOn = v; return this; }
        public Builder active(Boolean v) { this.active = v; return this; }
        public Builder underpowered(Boolean v) { this.underpowered = v; return this; }
        public Builder powerSuspect(Boolean v) { this.powerSuspect = v; return this; }
        public Builder hasInputs(Boolean v) { this.hasInputs = v; return this; }
        public Builder outputBlocked(Boolean v) { this.outputBlocked = v; return this; }
        public Builder storedEu(Long v) { this.storedEu = v; return this; }
        public Builder euCapacity(Long v) { this.euCapacity = v; return this; }
        public Builder toolboxInInventory(Boolean v) { this.toolboxInInventory = v; return this; }
        public Builder ductTapeInInventory(Boolean v) { this.ductTapeInInventory = v; return this; }
        public Builder malletInInventory(Boolean v) { this.malletInInventory = v; return this; }
        public Builder toolboxInStorage(Boolean v) { this.toolboxInStorage = v; return this; }
        public Builder ductTapeInStorage(Boolean v) { this.ductTapeInStorage = v; return this; }
        public Builder malletInStorage(Boolean v) { this.malletInStorage = v; return this; }

        public MaintenanceObservation build() {
            return new MaintenanceObservation(this);
        }
    }
}
