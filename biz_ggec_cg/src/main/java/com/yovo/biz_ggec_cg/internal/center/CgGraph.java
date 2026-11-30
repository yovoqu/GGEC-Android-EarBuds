package com.yovo.biz_ggec_cg.internal.center;

import android.content.Context;

import com.yovo.biz_ggec_cg.internal.center.catalog.CgCatalogImpl;
import com.yovo.biz_ggec_cg.internal.link.CgSessionImpl;
import com.yovo.biz_ggec_cg.provider.CgSchedulerImpl;
import com.yovo.biz_ggec_cg.provider.lib_bluetooth.CgBleCommandLink;
import com.yovo.biz_ggec_cg.provider.lib_bluetooth.CgClassicRadioAdapter;
import com.yovo.biz_ggec_cg.provider.lib_bluetooth.CgNearbyScanner;

/**
 * Composition root: the only place that builds provider adapters and wires the session, catalog and
 * nearby scan. Exposed outward only through {@code CgSdk}.
 */
public final class CgGraph {

    private final CgSessionImpl session;
    private final CgCatalogImpl catalog;
    private final CgNearbyScanner nearby;
    private final CgSchedulerImpl scheduler;
    private final CgBleCommandLink link;
    private final CgClassicRadioAdapter classic;

    private CgGraph(CgSessionImpl session, CgCatalogImpl catalog, CgNearbyScanner nearby,
                    CgSchedulerImpl scheduler, CgBleCommandLink link, CgClassicRadioAdapter classic) {
        this.session = session;
        this.catalog = catalog;
        this.nearby = nearby;
        this.scheduler = scheduler;
        this.link = link;
        this.classic = classic;
    }

    public static CgGraph open(Context context) {
        CgBleCommandLink link = CgBleCommandLink.open(context);
        CgSchedulerImpl scheduler = new CgSchedulerImpl();
        CgClassicRadioAdapter classic = CgClassicRadioAdapter.open(context);
        CgCatalogImpl catalog = new CgCatalogImpl();
        CgSessionImpl session = new CgSessionImpl(link, scheduler, classic, catalog,
                CgCatalogImpl.MODEL_CG01);
        CgNearbyScanner nearby = new CgNearbyScanner(link.bleClient());
        return new CgGraph(session, catalog, nearby, scheduler, link, classic);
    }

    public CgSessionImpl session() {
        return session;
    }

    public CgCatalogImpl catalog() {
        return catalog;
    }

    public CgNearbyScanner nearby() {
        return nearby;
    }

    public void close() {
        nearby.stop();
        session.close();
        classic.release();
        link.release();
        scheduler.shutdown();
    }
}
