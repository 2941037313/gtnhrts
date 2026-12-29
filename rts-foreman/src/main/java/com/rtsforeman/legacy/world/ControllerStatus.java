package com.rtsforeman.legacy.world;

/** GT 控制器界面收到状态同步后才有读数。客户端对象刚创建时的零值不能说明结构已成型。 */
public interface ControllerStatus {
    long gtnhrts$statusTime();

    int STRUCTURE_ERROR = 64;
    int MAINTENANCE_ERRORS = 63;
}
