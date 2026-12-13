package com.quietweibo.app.hooks;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import com.quietweibo.app.Feature;
import com.quietweibo.app.HookState;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

/**
 * 卡片列表广告。
 *
 * <p>微博的“发现/热点”页、榜单页、个人页卡片流等并不走 {@code BaseFlowListData}，
 * 而是 {@code com.sina.weibo.models.CardList} 或 {@code CardSearch}：
 * <ul>
 *   <li>{@code getCardList()} → {@code List<PageCardInfo>}：卡片广告在这里；</li>
 *   <li>{@code getCardMblogStatusList()} → {@code List<Status>}：卡片里的广告微博；</li>
 *   <li>{@code getHotwordList()} → {@code List<SearchHotword>}：
 *       “猜你想搜/大家正在搜”和热搜里的推广词。</li>
 * </ul>
 *
 * <p>热搜推广词的判定不只看 {@code promotion} 字符串：服务端还会用
 * {@code note_tag.text == "商"}（商业热搜）或 {@code note == "商"} 做标记，
 * 这类词没有 promotion、但同样是广告。三种标记命中任意一种就移除。
 *
 * <p>AD-03 与 AD-07 都会尝试安装，进程内只装一次；先启用的功能负责安装。
 */
final class CardListHooks {

    private static final String CARD_LIST = "com.sina.weibo.models.CardList";
    private static final String CARD_SEARCH = "com.sina.weibo.card.model.CardSearch";
    private static final String HOTWORD = "com.sina.weibo.models.SearchHotword";
    private static final String DISCOVER_SEARCH =
            "com.sina.weibo.page.discoverv2.DiscoverSearchServiceV2";
    private static final String COLLAPSABLE_GRID =
            "com.sina.weibo.pagecard.protect.card.CardCollapsableGridView";
    private static final String CARD_GRID = "com.sina.weibo.card.model.CardGrid";
    private static final String BIG_PIC_VIEW =
            "com.sina.weibo.pagecard.protect.card.NewCardBigPicView";
    private static final String CARD_BIG_PIC = "com.sina.weibo.card.model.CardBigPic";
    private static final String BANNER_ITEM =
            "com.sina.weibo.card.widget.BannerItemView";
    private static final String CARD_BIG_PIC_ITEM =
            "com.sina.weibo.card.model.CardBigPic$CardBigPicItem";
    private static final String ROOT_CONSTRAINT =
            "com.sina.weibo.componentservice.root.constraint.RootConstraintLayerView";
    private static final String GRAY_SPLIT =
            "com.sina.weibo.card.view.GraySplitLineCard";

    /** 带 {@code getHotwordList()} 的载体类；更新后若改名，只需在这里补候选。 */
    private static final String[] HOTWORD_HOLDERS = {CARD_LIST, CARD_SEARCH};

    /** note/note_tag 里表示商业推广的短标签。 */
    private static final String[] AD_TAGS = {"商", "广告", "推广", "赞助"};

    private static final AtomicBoolean sInstalled = new AtomicBoolean();

    private CardListHooks() {
    }

    static void install(XposedModule module, Feature f, ClassLoader cl) {
        if (sInstalled.get()) {
            return;
        }
        synchronized (CardListHooks.class) {
            if (sInstalled.get()) {
                return;
            }
            boolean any = false;
            FeedAdHooks.AdFilter filter = FeedAdHooks.AdFilter.create(module, f, cl);
            Class<?> cardList = HookKit.findClassOptional(module, f, cl, CARD_LIST);
            if (cardList != null) {
                any |= installFilter(module, f, cardList, "getCardList", filter);
                any |= installFilter(module, f, cardList, "getCardMblogStatusList", filter);
            }
            for (String holder : HOTWORD_HOLDERS) {
                Class<?> cls = HookKit.findClassOptional(module, f, cl, holder);
                if (cls != null) {
                    any |= installHotwordFilter(module, f, cl, cls);
                }
            }
            Class<?> discoverSearch = HookKit.findClassOptional(module, f, cl, DISCOVER_SEARCH);
            if (discoverSearch != null) {
                any |= installDiscoverHotwordFilters(module, f, cl, discoverSearch);
            }
            any |= installDiscoverBrandGridFilter(module, f, cl);
            any |= installDetailBigPicFilter(module, f, cl);
            any |= installBannerAdFilter(module, f, cl);
            if (any) {
                sInstalled.set(true);
                HookState.note(f, "卡片列表：CardList/CardSearch/发现页热搜推广词过滤"
                        + " + 发现页品牌横条 + 图文详情相关推荐");
            }
        }
    }

    private static boolean installFilter(XposedModule module, Feature f, Class<?> cardList,
                                         String methodName, FeedAdHooks.AdFilter filter) {
        Method method = HookKit.findMethodQuiet(cardList, methodName);
        return HookKit.install(module, f, "CardList#" + methodName, method, chain -> {
            Object result = chain.proceed();
            if (!(result instanceof List)) {
                return result;
            }
            try {
                List<?> filtered = filter.apply((List<?>) result);
                if (filter.lastRemoved > 0) {
                    HookKit.hit(module, f, "CardList#" + methodName + " removed="
                            + filter.lastRemoved + " last=" + filter.lastRemovedClass);
                }
                return filtered;
            } catch (Throwable t) {
                HookKit.error(module, f.id + " CardList filter failed", t);
                return result;
            }
        });
    }

    private static boolean installHotwordFilter(XposedModule module, Feature f, ClassLoader cl,
                                                Class<?> holder) {
        Class<?> hotword;
        Method getPromotion;
        Method getNoteTag;
        Method getTagText;
        Method getNote;
        try {
            hotword = Class.forName(HOTWORD, false, cl);
            getPromotion = hotword.getMethod("getPromotion");
            getPromotion.setAccessible(true);
            getNote = methodOrNull(hotword, "getNote");
            getNoteTag = methodOrNull(hotword, "getNoteTag");
            getTagText = getNoteTag == null ? null
                    : methodOrNull(getNoteTag.getReturnType(), "getText");
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " skip: SearchHotword markers unavailable");
            HookState.markNotFound(f, "热搜词标记不可用");
            return false;
        }
        Method method = HookKit.findMethodQuiet(holder, "getHotwordList");
        String label = holder.getSimpleName() + "#getHotwordList";
        return HookKit.install(module, f, label, method, chain -> {
            Object result = chain.proceed();
            if (!(result instanceof List)) {
                return result;
            }
            try {
                List<?> list = (List<?>) result;
                int removed = 0;
                for (int i = list.size() - 1; i >= 0; i--) {
                    Object item = list.get(i);
                    if (item == null || !hotword.isInstance(item)) {
                        continue;
                    }
                    if (isPromotedHotword(item, getPromotion, getNote, getNoteTag, getTagText)) {
                        list.remove(i);
                        removed++;
                    }
                }
                if (removed > 0) {
                    HookKit.hit(module, f, label + " removed=" + removed);
                }
                return list;
            } catch (Throwable t) {
                HookKit.error(module, f.id + " hotword filter failed", t);
                return result;
            }
        });
    }

    /**
     * 发现页热搜列表不走 CardList/CardSearch，而是由 DiscoverSearchServiceV2
     * 直接接收 {@code List<SearchHotword>}。在它更新 UI 前原地过滤。
     */
    private static boolean installDiscoverHotwordFilters(XposedModule module, Feature f,
                                                         ClassLoader cl, Class<?> service) {
        Class<?> hotword;
        Method getPromotion;
        Method getNote;
        Method getNoteTag;
        Method getTagText;
        try {
            hotword = Class.forName(HOTWORD, false, cl);
            getPromotion = hotword.getMethod("getPromotion");
            getPromotion.setAccessible(true);
            getNote = methodOrNull(hotword, "getNote");
            getNoteTag = methodOrNull(hotword, "getNoteTag");
            getTagText = getNoteTag == null ? null
                    : methodOrNull(getNoteTag.getReturnType(), "getText");
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " skip: DiscoverSearchHotword markers unavailable");
            return false;
        }
        boolean any = false;
        for (String name : new String[]{"a", "b", "c"}) {
            Method method = HookKit.findMethodQuiet(service, name, List.class);
            if (method == null) {
                continue;
            }
            String label = "DiscoverSearch#" + name + "(List)";
            any |= HookKit.install(module, f, label, method, chain -> {
                try {
                    Object arg = chain.getArg(0);
                    if (arg instanceof List) {
                        List<?> list = (List<?>) arg;
                        int removed = 0;
                        for (int i = list.size() - 1; i >= 0; i--) {
                            Object item = list.get(i);
                            if (item != null && hotword.isInstance(item)
                                    && isPromotedHotword(item, getPromotion, getNote,
                                    getNoteTag, getTagText)) {
                                list.remove(i);
                                removed++;
                            }
                        }
                        if (removed > 0) {
                            HookKit.hit(module, f, label + " removed=" + removed);
                        }
                    }
                } catch (Throwable t) {
                    HookKit.error(module, f.id + " discover hotword filter failed", t);
                }
                return chain.proceed();
            });
        }
        return any;
    }

    /**
     * 发现页热搜下方、频道 Tab 上方的品牌横条（例如“vivo S70 新品发布”）。
     *
     * <p>它是 {@code DiscoverRecycleView} 里的 {@code CardCollapsableGridView}，
     * 数据是 mode=3 的 {@code CardGrid}，{@code PageCardInfo#isAd()} 并不为 true。
     * 广告特征藏在每个 {@code CardGridItem} 的曝光参数里：
     * {@code action_log} 含 {@code adid=...}，图片来自 {@code simg.s.weibo.com/ads/...}。
     * 命中任意一项就隐藏整张卡；普通热搜网格没有这些标记。
     */
    private static boolean installDiscoverBrandGridFilter(XposedModule module, Feature f,
                                                          ClassLoader cl) {
        Class<?> grid = HookKit.findClassOptional(module, f, cl, COLLAPSABLE_GRID);
        if (grid == null) {
            return false;
        }
        Class<?> cardInfo;
        try {
            cardInfo = Class.forName("com.sina.weibo.card.model.PageCardInfo", false, cl);
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " skip: PageCardInfo not found");
            return false;
        }
        Method setCardInfo = HookKit.findMethodQuiet(grid, "setCardInfo", cardInfo);
        return HookKit.install(module, f, "DiscoverBrandGrid#setCardInfo", setCardInfo,
                chain -> {
            try {
                Object result = chain.proceed();
                boolean ad = isAdBrandGrid(chain.getArg(0));
                Object self = chain.getThisObject();
                if (self instanceof View) {
                    View view = (View) self;
                    if (ad) {
                        HookKit.hit(module, f, "discover brand grid hidden");
                        collapse(view);
                        // 绑定流程可能在 setCardInfo 之后又把 itemView 置回 VISIBLE，
                        // 下一轮消息再压一次，确保布局前仍是 GONE。
                        view.post(() -> {
                            if (view.getVisibility() != View.GONE) {
                                HookKit.hit(module, f, "discover brand grid hidden deferred");
                            }
                            collapse(view);
                        });
                    } else {
                        restore(view);
                    }
                }
                return result;
            } catch (Throwable t) {
                HookKit.error(module, f.id
                        + " intercept error DiscoverBrandGrid#setCardInfo", t);
                return chain.proceed();
            }
        });
    }

    /**
     * 图文详情底部的“相关推荐”大图卡（例如“去芭芭农场种果树”）。
     *
     * <p>由 {@code NewCardBigPicView} 承载 {@code CardBigPic}，外层
     * {@code PageCardInfo#isAd()} 同样不一定为 true；广告标记在
     * {@code CardBigPicItem#getAdid/getAdTopTitle/getAdPromotion}。
     * 命中后隐藏整张卡并压 0 高，评论区的普通推荐不受影响。
     */
    private static boolean installDetailBigPicFilter(XposedModule module, Feature f,
                                                     ClassLoader cl) {
        Class<?> view = HookKit.findClassOptional(module, f, cl, BIG_PIC_VIEW);
        if (view == null) {
            return false;
        }
        Class<?> cardInfo;
        try {
            cardInfo = Class.forName("com.sina.weibo.card.model.PageCardInfo", false, cl);
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " skip: PageCardInfo not found");
            return false;
        }
        Method setCardInfo = HookKit.findMethodQuiet(view, "setCardInfo", cardInfo);
        boolean any = HookKit.install(module, f, "DetailBigPic#setCardInfo", setCardInfo,
                chain -> {
            try {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof View && isAdBigPic(chain.getArg(0))) {
                    View card = (View) self;
                    HookKit.hit(module, f, "detail big pic ad hidden");
                    collapse(card);
                    card.post(() -> collapse(card));
                }
                return result;
            } catch (Throwable t) {
                HookKit.error(module, f.id + " intercept error DetailBigPic#setCardInfo", t);
                return chain.proceed();
            }
        });
        Method update = HookKit.findMethodQuiet(view, "update");
        any |= HookKit.install(module, f, "DetailBigPic#update", update, chain -> {
            try {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof View) {
                    View card = (View) self;
                    // 标题条/分割线/横幅是相邻的 RecyclerView item，绑定与挂载有先后；
                    // 立即扫一次，再在接下来几帧补扫，避免标题尚未绑定时漏掉。
                    hideRelatedRecommend(module, f, card);
                    card.post(() -> hideRelatedRecommend(module, f, card));
                    card.postDelayed(() -> hideRelatedRecommend(module, f, card), 300);
                }
                return result;
            } catch (Throwable t) {
                HookKit.error(module, f.id + " intercept error DetailBigPic#update", t);
                return chain.proceed();
            }
        });
        return any;
    }

    /**
     * 相关推荐模块由三个相邻的 RecyclerView item 组成：
     * {@code RootConstraintLayerView}（标题“相关推荐/广告/X”）、
     * {@code GraySplitLineCard}（分割线）、{@code NewCardBigPicView}（横幅）。
     * 横幅本身不一定带广告字段，因此以相邻标题里的“相关推荐/广告”文案为准，
     * 命中后把整组三件一起隐藏并压 0 高。
     */
    private static void hideRelatedRecommend(XposedModule module, Feature f, View card) {
        ViewParent rawParent = card.getParent();
        if (!(rawParent instanceof ViewGroup)) {
            return;
        }
        ViewGroup parent = (ViewGroup) rawParent;
        int index = parent.indexOfChild(card);
        if (index < 0) {
            return;
        }
        int start = index;
        boolean related = false;
        for (int i = index - 1; i >= 0 && i >= index - 3; i--) {
            View sibling = parent.getChildAt(i);
            if (sibling == null) {
                break;
            }
            String name = sibling.getClass().getName();
            if (GRAY_SPLIT.equals(name)) {
                start = i;
                continue;
            }
            if (ROOT_CONSTRAINT.equals(name)) {
                start = i;
                // 有的版本 FlowTextView 的文本不在 getText() 里，用右侧关闭 X
                // （DotIconView2 / title_dot_right）作为广告标题的结构指纹。
                related = hasText(sibling, "广告") || hasCloseButton(sibling);
                break;
            }
            break;
        }
        if (!related) {
            return;
        }
        int hidden = 0;
        for (int i = start; i <= index; i++) {
            View sibling = parent.getChildAt(i);
            if (sibling != null) {
                collapse(sibling);
                hidden++;
            }
        }
        if (hidden > 0) {
            HookKit.hit(module, f, "detail related recommend hidden count=" + hidden);
        }
    }

    private static boolean hasCloseButton(View view) {
        if (view.getClass().getName()
                .equals("com.sina.weibo.flow.componentwbdyna.dot.DotIconView2")) {
            return true;
        }
        if (view.getId() != View.NO_ID) {
            try {
                if ("title_dot_right".equals(view.getResources()
                        .getResourceEntryName(view.getId()))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasCloseButton(group.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasText(View view, String text) {
        if (view instanceof TextView) {
            CharSequence value = ((TextView) view).getText();
            if (value != null && value.toString().contains(text)) {
                return true;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), text)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 相关推荐横幅最终由 {@code BannerItemView} 绑定 {@code CardBigPicItem}。
     * 有的版本 {@code setCardInfo} 复用旧 View，不一定再次触发，因此再挂一层绑定入口；
     * 命中广告项后向上找到 {@code NewCardBigPicView} 整卡隐藏。
     */
    private static boolean installBannerAdFilter(XposedModule module, Feature f,
                                                 ClassLoader cl) {
        Class<?> banner = HookKit.findClassOptional(module, f, cl, BANNER_ITEM);
        if (banner == null) {
            return false;
        }
        Class<?> item;
        try {
            item = Class.forName(CARD_BIG_PIC_ITEM, false, cl);
        } catch (Throwable t) {
            HookKit.warn(module, f.id + " skip: CardBigPicItem not found");
            return false;
        }
        Method bind = HookKit.findMethodQuiet(banner, "a", item);
        return HookKit.install(module, f, "BannerItem#bind", bind, chain -> {
            try {
                Object result = chain.proceed();
                Object data = chain.getArg(0);
                Object self = chain.getThisObject();
                if (self instanceof View && isAdBigPicItem(data)) {
                    View card = findAncestor((View) self, BIG_PIC_VIEW);
                    View target = card != null ? card : (View) self;
                    HookKit.hit(module, f, "detail banner ad hidden item="
                            + data.getClass().getSimpleName()
                            + " top=" + invoke(data.getClass(), data, "getAdTopTitle")
                            + " adid=" + invoke(data.getClass(), data, "getAdid"));
                    collapse(target);
                    target.post(() -> collapse(target));
                }
                return result;
            } catch (Throwable t) {
                HookKit.error(module, f.id + " intercept error BannerItem#bind", t);
                return chain.proceed();
            }
        });
    }

    private static boolean isAdBigPicItem(Object item) {
        if (item == null) {
            return false;
        }
        Class<?> c = item.getClass();
        if (nonEmpty(invoke(c, item, "getAdid"))
                || nonEmpty(invoke(c, item, "getAdPromotion"))) {
            return true;
        }
        Object top = invoke(c, item, "getAdTopTitle");
        if (top instanceof String && isAdTagText((String) top)) {
            return true;
        }
        Object action = invoke(c, item, "getActionLog");
        return action instanceof String && isAdActionLog((String) action);
    }

    private static View findAncestor(View view, String className) {
        ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (className.equals(parent.getClass().getName())) {
                return (View) parent;
            }
            parent = parent.getParent();
        }
        return null;
    }

    /** CardBigPic 的任意子项带 adid / adTopTitle / promotion 即视为广告卡。 */
    private static boolean isAdBigPic(Object info) {
        if (info == null || !isBigPicModel(info.getClass())) {
            return false;
        }
        try {
            Object items = info.getClass().getMethod("getPicItems").invoke(info);
            if (!(items instanceof Object[])) {
                return false;
            }
            for (Object item : (Object[]) items) {
                if (isAdBigPicItem(item)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isBigPicModel(Class<?> cls) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            if (CARD_BIG_PIC.equals(c.getName())) {
                return true;
            }
        }
        return false;
    }

    private static boolean nonEmpty(Object value) {
        return value instanceof String && !((String) value).isEmpty();
    }

    /** action_log 的 adid、ads 图片路径、推广单字段，任意命中即视为品牌广告卡。 */
    private static boolean isAdBrandGrid(Object info) {
        if (info == null || !CARD_GRID.equals(info.getClass().getName())) {
            return false;
        }
        try {
            Object items = info.getClass().getMethod("getGridItems").invoke(info);
            if (!(items instanceof List)) {
                return false;
            }
            for (Object item : (List<?>) items) {
                if (item == null) {
                    continue;
                }
                Class<?> c = item.getClass();
                Object action = invoke(c, item, "getActionLog");
                if (action instanceof String && isAdActionLog((String) action)) {
                    return true;
                }
                Object pic = invoke(c, item, "getPic");
                if (pic instanceof String && isAdPic((String) pic)) {
                    return true;
                }
                Object promotion = invoke(c, item, "getAdPromotion");
                if (promotion instanceof String && !((String) promotion).isEmpty()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isAdActionLog(String log) {
        return log.contains("adid=") || log.contains("\"adid\"")
                || log.contains("mod_src=s_finder");
    }

    private static boolean isAdTagText(String text) {
        return text.contains("广告") || text.contains("推广")
                || text.contains("赞助") || text.contains("商业");
    }

    private static boolean isAdPic(String url) {
        return url.contains("/ads/") || url.contains("ads%2F");
    }

    private static Object invoke(Class<?> cls, Object target, String name) {
        try {
            return cls.getMethod(name).invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void collapse(View view) {
        view.setVisibility(View.GONE);
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params != null && params.height != 0) {
            params.height = 0;
            view.setLayoutParams(params);
        }
        ViewParent parent = view.getParent();
        if (parent instanceof View) {
            ((View) parent).requestLayout();
        }
    }

    private static void restore(View view) {
        if (view.getVisibility() == View.GONE) {
            view.setVisibility(View.VISIBLE);
        }
        ViewGroup.LayoutParams params = view.getLayoutParams();
        if (params != null && params.height == 0) {
            params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            view.setLayoutParams(params);
        }
    }

    /** 推广标记：promotion 非空，或 note/note_tag 打了“商/广告/推广/赞助”标签。 */
    private static boolean isPromotedHotword(Object item, Method getPromotion, Method getNote,
                                             Method getNoteTag, Method getTagText) {
        try {
            Object promotion = getPromotion.invoke(item);
            if (promotion instanceof String && !((String) promotion).isEmpty()) {
                return true;
            }
            if (getNote != null) {
                if (isAdTag(getNote.invoke(item))) {
                    return true;
                }
            }
            if (getNoteTag != null && getTagText != null) {
                Object tag = getNoteTag.invoke(item);
                if (tag != null && isAdTag(getTagText.invoke(tag))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isAdTag(Object value) {
        if (!(value instanceof String)) {
            return false;
        }
        String text = ((String) value).trim();
        if (text.isEmpty()) {
            return false;
        }
        for (String tag : AD_TAGS) {
            if (text.equals(tag)) {
                return true;
            }
        }
        return false;
    }

    private static Method methodOrNull(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            return null;
        }
    }
}
