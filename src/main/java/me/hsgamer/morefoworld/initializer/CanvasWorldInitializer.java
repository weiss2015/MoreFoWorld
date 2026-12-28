package me.hsgamer.morefoworld.initializer;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * The world initializer of Canvas, the API of Canvas is called through reflection, so that this
 * class does not depend on the types of canvas-api.
 */
public final class CanvasWorldInitializer implements WorldInitializer {
    /**
     * A class of Canvas to check whether the server is Canvas, {@code io.canvasmc.canvas.region.WorldRegionizer}.
     */
    private static final String CANVAS_MARKER = "io.canvasmc.canvas.region.WorldRegionizer";

    public static boolean isAvailable() {
        try {
            Class.forName(CANVAS_MARKER);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Maps {@code io.canvasmc.canvas.WorldUnloadResult} to {@link Feedback} by its name.
     *
     * @param result the result of the unload
     * @return the feedback of the result
     */
    private static Feedback unloadFeedback(Object result) {
        String name = result instanceof Enum<?> unloadResult ? unloadResult.name() : "";
        return switch (name) {
            case "SUCCESS" -> Feedback.SUCCESS;
            case "FAIL_PLAYERS_JOINING", "FAIL_PLAYERS_PRESENT" -> Feedback.PLAYERS_ONLINE;
            case "FAIL_ALREADY_UNLOADING" -> Feedback.WORLD_NOT_FOUND;
            case "FAIL_IS_OVERWORLD" -> Feedback.CANNOT_UNLOAD_OVERWORLD;
            case "FAIL_UNLOAD_EVENT" -> Feedback.UNLOAD_CANCELLED;
            default -> Feedback.ERROR;
        };
    }

    /**
     * Canvas only allows loading and unloading worlds on the global region thread (or on the main thread during
     * startup). Runs the task right away when there is no current region, which covers both cases, and defers it
     * onto the global region thread when called from the region thread of a world (e.g. a player command).
     *
     * @param plugin the plugin that schedules the task
     * @param task   the task to run
     */
    private static void runGlobal(Plugin plugin, Runnable task) {
        if (TickRegionScheduler.getCurrentRegion() == null) {
            task.run();
        } else {
            Bukkit.getGlobalRegionScheduler().execute(plugin, task);
        }
    }

    @Override
    public CompletableFuture<FeedbackWorld> addWorld(WorldCreator creator) {
        CompletableFuture<FeedbackWorld> future = new CompletableFuture<>();
        runGlobal(JavaPlugin.getProvidingPlugin(CanvasWorldInitializer.class), () -> future.complete(addWorld0(creator)));
        return future;
    }

    private FeedbackWorld addWorld0(WorldCreator creator) {
        String name = creator.name();
        if (Bukkit.getWorld(name) != null || Bukkit.getWorld(creator.key()) != null) {
            return Feedback.WORLD_ALREADY_EXISTS.toFeedbackWorld();
        }
        try {
            World world = Bukkit.createWorld(creator);
            if (world != null) {
                return Feedback.SUCCESS.toFeedbackWorld(world);
            }
            return Feedback.ERROR.toFeedbackWorld(new RuntimeException("World creation returned null"));
        } catch (Throwable throwable) {
            return Feedback.ERROR.toFeedbackWorld(throwable);
        }
    }

    /**
     * {@code Server#unloadWorldAsync(World, boolean, Consumer)}, the consumer is
     * {@code java.util.function.Consumer<io.canvasmc.canvas.WorldUnloadResult>}, which erases to
     * {@link Consumer} and can be implemented without the type of Canvas.
     */
    @Override
    public CompletableFuture<Feedback> unloadWorld(Plugin plugin, World world, boolean save) {
        CompletableFuture<Feedback> future = new CompletableFuture<>();
        runGlobal(plugin, () -> {
            try {
                Method unloadWorldAsync = Server.class.getMethod("unloadWorldAsync", World.class, boolean.class, Consumer.class);
                Consumer<Object> callback = result -> future.complete(unloadFeedback(result));
                unloadWorldAsync.invoke(Bukkit.getServer(), world, save, callback);
            } catch (ReflectiveOperationException exception) {
                plugin.getLogger().log(Level.WARNING, "Failed to unload world " + world.getName(), exception);
                future.complete(Feedback.ERROR);
            }
        });
        return future;
    }
}
