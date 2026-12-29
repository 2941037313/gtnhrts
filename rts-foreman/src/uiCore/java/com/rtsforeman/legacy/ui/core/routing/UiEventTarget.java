package com.rtsforeman.legacy.ui.core.routing;

import com.rtsforeman.legacy.ui.core.event.UiEventReply;
import com.rtsforeman.legacy.ui.core.event.UiKeyEvent;
import com.rtsforeman.legacy.ui.core.event.UiPointerEvent;

/** 统一路由器调用的最小平台无关目标接口。 */
public interface UiEventTarget {
    UiEventReply handlePointer(UiPointerEvent event);

    UiEventReply handleKey(UiKeyEvent event);

    /** 返回 true 表示本层已响应 Escape 并关闭或取消。 */
    boolean handleEscape();
}
