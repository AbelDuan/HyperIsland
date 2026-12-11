package com.android.systemui.faceisland;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 暂存亮屏状态提交前的真实认证事件，只允许交接给紧邻的同一锁屏周期。 */
public final class FaceIslandWakeBuffer<T> {
    public static final long MAX_WAIT_MS = 3500;
    private T request;
    private Object repository;
    private int user;
    private long boundary, showRequest, startedAt;
    private final ArrayList<Event> events = new ArrayList<Event>();

    /** 保留原始事件时间与身份，回放不伪造一次新的认证。 */
    public static final class Event {
        public final String name, detail;
        public final Object owner;
        public final int user, code;
        public final boolean flag;
        public final long at;
        public Event(String name, Object owner, int user, int code, boolean flag, String detail, long at) {
            this.name = name; this.owner = owner; this.user = user; this.code = code;
            this.flag = flag; this.detail = detail; this.at = at;
        }
    }

    /** 每次实际 authenticate 替换上一候选，检测状态不能建立候选。 */
    public void start(T next, Object repo, int selectedUser, long epoch, long lockRequest,
                      long at, Event event) {
        if (next != null && next == request && repo == repository && selectedUser == user
                && epoch == boundary) {
            if (event != null && !containsEvent(event)) events.add(event);
            return;
        }
        clear();
        if (next == null || repo == null || selectedUser < 0) return;
        request = next; repository = repo; user = selectedUser;
        boundary = epoch; showRequest = lockRequest; startedAt = at;
        if (event != null) events.add(event);
    }

    public boolean append(T expected, Event event) {
        if (request == null || expected != request || event == null
                || Math.abs(event.at - startedAt) > MAX_WAIT_MS || events.size() >= 8) return false;
        events.add(event);
        return true;
    }

    /** 极快成功可能先退锁，保留实际退出时间供成功画面合并收起。 */
    public boolean appendExit(Event event, long epoch, long lockRequest) {
        return boundary == epoch && showRequestMatches(lockRequest)
                && ("HIDE".equals(event.name)
                    || "HIDE_ANIMATION_FINISHED".equals(event.name))
                && append(request, event);
    }

    private boolean valid(Object repo, int selectedUser, long epoch, long lockRequest, long now) {
        boolean result = request != null && repository == repo && user == selectedUser
                && boundary == epoch && showRequestMatches(lockRequest)
                && now >= startedAt && now - startedAt <= MAX_WAIT_MS;
        if (!result) clear();
        return result;
    }

    /** 当前锁屏请求短暂无效时，仍允许同一认证候选继续交接。 */
    private boolean showRequestMatches(long current) {
        return showRequest < 0 || current < 0 || showRequest == current;
    }

    /** 当前候选是否正在使用容错的锁屏请求匹配。 */
    public boolean isShowRequestTolerated(long current) {
        return request != null && showRequest >= 0 && current >= 0 && showRequest != current;
    }

    public boolean hasAccepted(Object repo, int selectedUser, long epoch, long lockRequest, long now) {
        if (!valid(repo, selectedUser, epoch, lockRequest, now)) return false;
        long producedAt = -1;
        for (Event event : sortedEvents()) {
            if (event.user != user) continue;
            if ("FACE_PRODUCED".equals(event.name)) producedAt = event.at;
            if ("FACE_ACCEPTED".equals(event.name) && producedAt >= 0 && event.at >= producedAt) return true;
        }
        return false;
    }

    /** 查看排序后的事件；回放完成前不清空，避免单个异常吞掉剩余事件。 */
    public List<Event> peek(Object repo, int selectedUser, long epoch, long lockRequest, long now) {
        if (!valid(repo, selectedUser, epoch, lockRequest, now)) return Collections.emptyList();
        return sortedEvents();
    }

    /** 回放成功后只移除已经处理的事件，保留其余候选。 */
    public void drop(List<Event> processed) {
        if (processed != null && !processed.isEmpty()) events.removeAll(processed);
        if (events.isEmpty()) clear();
    }

    private List<Event> sortedEvents() {
        List<Event> result = new ArrayList<Event>(events);
        Collections.sort(result, (left, right) -> {
            int time = Long.compare(left.at, right.at);
            if (time != 0) return time;
            return Integer.compare(events.indexOf(left), events.indexOf(right));
        });
        return result;
    }

    private boolean containsEvent(Event target) {
        for (Event event : events) {
            if (event.name.equals(target.name) && event.at == target.at
                    && event.owner == target.owner) return true;
        }
        return false;
    }

    public void clear() {
        request = null; repository = null;
        events.clear();
    }
}
