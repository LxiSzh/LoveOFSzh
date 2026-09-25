package com.lx.loveofszh.service;

import com.lx.loveofszh.bytecode.Helper;

import net.minecraftforge.forgespi.locating.IModFile;
import net.minecraftforge.forgespi.locating.IModLocator;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public class LOSModLocator implements IModLocator {

    private static volatile boolean initDone = false;

    public LOSModLocator() {
    }

    @Override
    public List<ModFileOrException> scanMods() {
        ensureLosInit();
        return Collections.emptyList();
    }

    @Override
    public String name() {
        return "los_modlocator";
    }

    @Override
    public void scanFile(IModFile modFile, Consumer<Path> pathConsumer) {

    }

    @Override
    public void initArguments(Map<String, ?> arguments) {
    }

    @Override
    public boolean isValid(IModFile modFile) {
        return true;
    }

    private static synchronized void ensureLosInit() {
        if (initDone) {
            return;
        }
        System.out.println("[LOS] LOSModLocator.ensureLosInit() start");

        try {
            LOSEarlyWindowProvider.ensureServiceDiscovery();
        } catch (Throwable t) {
            System.out.println("[LOS] guard failed");
            t.printStackTrace(System.out);
        }

        try {
            TransformService.initClassFixer();
        } catch (Throwable t) {
            System.out.println("[LOS] class fixer failed");
            t.printStackTrace(System.out);
        }

        if (!LOSEarlyWindowProvider.finishStartupCleanupBeforeCoexistence()) {
            System.out.println("[LOS] startup cleanup barrier incomplete; coexistence deferred");
            return;
        }

        System.out.println("[LOS] coexistenceCoreAndMod: begin");
        try {
            if (!Helper.coexistenceCoreAndMod()) {
                System.out.println("[LOS] coexistenceCoreAndMod: incomplete; will retry");
                return;
            }
            System.out.println("[LOS] coexistenceCoreAndMod: complete");
            initDone = true;
        } catch (Throwable t) {
            System.out.println("[LOS] module init failed; will retry");
            t.printStackTrace(System.out);
        }
        if (initDone) {
            System.out.println("[LOS] LOSModLocator.ensureLosInit() done");
        }
    }
}
