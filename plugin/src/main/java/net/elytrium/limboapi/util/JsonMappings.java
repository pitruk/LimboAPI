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

package net.elytrium.limboapi.util;

import com.google.gson.Gson;
import java.io.Reader;
import java.util.Map;

/** Utility methods for deserializing JSON mapping resources. */
public final class JsonMappings {

  private JsonMappings() {
  }

  /**
   * Reads a JSON object without depending on Gson's internal map implementation.
   *
   * <p>Velocity-compatible proxies can bundle different Gson implementations. The concrete map
   * type is irrelevant to LimboAPI; only the {@link Map} contract is used.</p>
   *
   * @param gson Gson instance used to deserialize the resource
   * @param reader mapping resource reader
   * @param <K> key type expected by the caller
   * @param <V> value type expected by the caller
   * @return the deserialized object as a map
   */
  @SuppressWarnings("unchecked")
  public static <K, V> Map<K, V> readMap(Gson gson, Reader reader) {
    Object value = gson.fromJson(reader, Map.class);
    if (value instanceof Map<?, ?> map) {
      return (Map<K, V>) map;
    }

    throw new IllegalStateException("Expected a JSON object in LimboAPI mapping resource");
  }
}
