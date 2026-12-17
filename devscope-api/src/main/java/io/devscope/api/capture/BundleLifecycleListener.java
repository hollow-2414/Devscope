package io.devscope.api.capture;

/** Receives best-effort, asynchronous lifecycle notifications for evidence bundles. */
@FunctionalInterface
public interface BundleLifecycleListener {
    void onBundleLifecycle(BundleLifecycleEvent event);
}
