package top.niunaijun.blackbox.moduleapi;

/**
 * Entry point of a module package.
 *
 * A module declares its entry class in the manifest meta-data
 * {@code module.entry} (fully qualified class name) and the guest
 * packages it applies to in {@code module.scope} (comma separated
 * package names). {@code module.name} is an optional display name.
 *
 * When a guest process starts and the module is enabled and in scope,
 * the body loads the module dex in memory, creates the entry class
 * through its no-argument constructor and calls {@link #onLoad} once,
 * before the guest application object is created. A failure inside
 * one module does not stop the guest or other modules.
 */
public interface ModuleEntry {

    void onLoad(ModuleContext context) throws Exception;
}
