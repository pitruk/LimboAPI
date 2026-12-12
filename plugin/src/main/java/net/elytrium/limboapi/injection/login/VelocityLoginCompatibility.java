/*
 * Copyright (C) 2021 - 2025 Elytrium
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package net.elytrium.limboapi.injection.login;

import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.config.VelocityConfiguration;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import net.elytrium.commons.utils.reflection.ReflectionException;

/**
 * Adapts the login lifecycle shared by official Velocity and compatible forks.
 *
 * <p>Official Velocity registers a player synchronously after {@code LoginEvent}. Velocity-CTD
 * registers asynchronously before permissions and {@code LoginEvent}, then finalizes its identity
 * lock after {@code PostLoginEvent}. All optional internals are resolved once when this class is
 * initialized so the login hot path does not repeatedly perform method discovery.</p>
 */
final class VelocityLoginCompatibility {

  static final VelocityLoginCompatibility INSTANCE = new VelocityLoginCompatibility();

  private final Method playerInfoForwardingMode;
  private final Method canRegisterConnection;
  private final Method registerConnection;
  private final boolean registersBeforeLoginEvent;
  private final MethodHandle markLoginEventFired;
  private final Method getPlayerRegistry;
  private final Method finalizeLogin;
  private final Method getClusterPlayerService;
  private final Method onClusterPlayerConnect;
  private final Method onClusterPlayerConnectAsync;
  private final Method onClusterPlayerLoginAborted;
  private final MethodHandle fullyConnected;

  private VelocityLoginCompatibility() {
    try {
      this.playerInfoForwardingMode = VelocityConfiguration.class.getMethod("getPlayerInfoForwardingMode");
      this.canRegisterConnection = findPublicMethod(
          VelocityServer.class, "canRegisterConnection", ConnectedPlayer.class);
      this.registerConnection = VelocityServer.class.getMethod("registerConnection", ConnectedPlayer.class);

      Class<?> registrationType = this.registerConnection.getReturnType();
      if (registrationType == boolean.class || registrationType == Boolean.class) {
        this.registersBeforeLoginEvent = false;
      } else if (CompletionStage.class.isAssignableFrom(registrationType)) {
        this.registersBeforeLoginEvent = true;
      } else {
        throw new IllegalStateException("Unsupported Velocity registerConnection return type: "
            + registrationType.getName());
      }

      this.markLoginEventFired = findVirtualHandle(
          ConnectedPlayer.class, "markLoginEventFired", MethodType.methodType(void.class));
      this.getPlayerRegistry = findPublicMethod(VelocityServer.class, "getPlayerRegistry");
      this.finalizeLogin = this.getPlayerRegistry == null ? null : findPublicMethod(
          this.getPlayerRegistry.getReturnType(), "finalizeLogin", ConnectedPlayer.class);

      boolean hasLoginMarker = this.markLoginEventFired != null;
      boolean hasLoginFinalizer = this.getPlayerRegistry != null && this.finalizeLogin != null;
      if (hasLoginMarker != hasLoginFinalizer) {
        throw new IllegalStateException("Incomplete Velocity login lifecycle detected: login marker and finalizer must coexist");
      }
      if (this.registersBeforeLoginEvent && !hasLoginMarker) {
        throw new IllegalStateException("Asynchronous Velocity registration requires login lifecycle support");
      }

      this.getClusterPlayerService = findPublicMethod(VelocityServer.class, "getClusterPlayerService");
      this.onClusterPlayerConnect = this.getClusterPlayerService == null ? null : findPublicMethod(
          this.getClusterPlayerService.getReturnType(), "onPlayerConnect", ConnectedPlayer.class);
      this.onClusterPlayerConnectAsync = this.getClusterPlayerService == null ? null : findPublicMethod(
          this.getClusterPlayerService.getReturnType(), "onPlayerConnectAsync", ConnectedPlayer.class);
      this.onClusterPlayerLoginAborted = this.getClusterPlayerService == null ? null : findPublicMethod(
          this.getClusterPlayerService.getReturnType(), "onPlayerLoginAborted", ConnectedPlayer.class);
      if (this.getClusterPlayerService != null && this.onClusterPlayerConnect == null
          && this.onClusterPlayerConnectAsync == null) {
        throw new IllegalStateException("Velocity exposes a cluster player service without an onPlayerConnect hook");
      }

      this.fullyConnected = findVirtualHandle(
          ConnectedPlayer.class, "fullyConnected", MethodType.methodType(void.class));
    } catch (ReflectiveOperationException e) {
      throw new ReflectionException(e);
    }
  }

  boolean canRegisterConnection(VelocityServer server, ConnectedPlayer player) {
    if (this.canRegisterConnection == null) {
      // Forks with atomic asynchronous registration perform this check in registerConnection.
      return true;
    }

    return requireBoolean(invoke(this.canRegisterConnection, server, player), "canRegisterConnection");
  }

  boolean isPlayerInfoForwardingDisabled(VelocityConfiguration configuration) {
    Object forwardingMode = invoke(this.playerInfoForwardingMode, configuration);
    return forwardingMode instanceof Enum<?> mode && mode.name().equals("NONE");
  }

  boolean registersBeforeLoginEvent() {
    return this.registersBeforeLoginEvent;
  }

  CompletableFuture<Boolean> registerConnection(VelocityServer server, ConnectedPlayer player) {
    Object result = invoke(this.registerConnection, server, player);
    if (result instanceof CompletionStage<?> stage) {
      return stage.thenApply(value -> requireBoolean(value, "registerConnection")).toCompletableFuture();
    }

    return CompletableFuture.completedFuture(requireBoolean(result, "registerConnection"));
  }

  boolean markLoginEventFired(ConnectedPlayer player) {
    if (this.markLoginEventFired == null) {
      return false;
    }

    invoke(this.markLoginEventFired, player);
    return true;
  }

  CompletableFuture<Boolean> completeProxyLogin(VelocityServer server, ConnectedPlayer player) {
    if (this.getClusterPlayerService == null) {
      return CompletableFuture.completedFuture(true);
    }

    Object clusterPlayerService = invoke(this.getClusterPlayerService, server);
    if (this.onClusterPlayerConnectAsync != null) {
      Object result = invoke(this.onClusterPlayerConnectAsync, clusterPlayerService, player);
      if (result instanceof CompletionStage<?> stage) {
        return stage.thenApply(value -> requireBoolean(value, "onPlayerConnectAsync")).toCompletableFuture();
      }
      throw new IllegalStateException("onPlayerConnectAsync returned "
          + (result == null ? "null" : result.getClass().getName()) + " instead of CompletionStage");
    }

    return CompletableFuture.completedFuture(
        requireBoolean(invoke(this.onClusterPlayerConnect, clusterPlayerService, player), "onPlayerConnect"));
  }

  void markFullyConnected(ConnectedPlayer player) {
    if (this.fullyConnected != null) {
      invoke(this.fullyConnected, player);
    }
  }

  void abortProxyLogin(VelocityServer server, ConnectedPlayer player) {
    if (this.getClusterPlayerService == null || this.onClusterPlayerLoginAborted == null) {
      return;
    }

    Object clusterPlayerService = invoke(this.getClusterPlayerService, server);
    invoke(this.onClusterPlayerLoginAborted, clusterPlayerService, player);
  }

  void finalizeLogin(VelocityServer server, ConnectedPlayer player) {
    if (this.getPlayerRegistry == null) {
      return;
    }

    Object playerRegistry = invoke(this.getPlayerRegistry, server);
    invoke(this.finalizeLogin, playerRegistry, player);
  }

  private static Method findPublicMethod(Class<?> owner, String name, Class<?>... parameterTypes) {
    Method result = null;
    for (Method method : owner.getMethods()) {
      if (method.getName().equals(name) && Arrays.equals(method.getParameterTypes(), parameterTypes)
          && (result == null || result.isBridge() && !method.isBridge())) {
        result = method;
      }
    }
    return result;
  }

  private static MethodHandle findVirtualHandle(Class<?> owner, String name, MethodType type)
      throws IllegalAccessException {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVirtual(owner, name, type);
    } catch (NoSuchMethodException ignored) {
      return null;
    }
  }

  private static Object invoke(Method method, Object receiver, Object... arguments) {
    try {
      return method.invoke(receiver, arguments);
    } catch (IllegalAccessException e) {
      throw new ReflectionException(e);
    } catch (InvocationTargetException e) {
      throw new ReflectionException(e.getCause());
    }
  }

  private static void invoke(MethodHandle method, ConnectedPlayer player) {
    try {
      method.invoke(player);
    } catch (Throwable e) {
      throw new ReflectionException(e);
    }
  }

  private static boolean requireBoolean(Object value, String operation) {
    if (value instanceof Boolean result) {
      return result;
    }
    throw new IllegalStateException(operation + " returned "
        + (value == null ? "null" : value.getClass().getName()) + " instead of boolean");
  }
}
