/**
 * Definitions for per-player or per-entity data: {@link me.stella.eidos.data.contract.ComponentKey},
 * {@link me.stella.eidos.data.contract.DataComponent}, {@link me.stella.eidos.data.contract.ComponentProvider}
 * and {@link me.stella.eidos.data.contract.ThreadPolicy}, plus the read-only
 * {@link me.stella.eidos.data.contract.ComponentLookup} from {@code EidosService#components()}.
 * <p>
 * Parameters and return values are non-null unless annotated {@code @Nullable}.
 * <p>
 * Status: Eidos only registers keys and providers (through {@code EidosScope#register} and
 * {@code registerProvider}, so a closing scope releases them) and lets you look them up. It does not load, save
 * or instantiate components, does not call {@code DataComponent#onAttach}/{@code onDetach}, and does not enforce
 * a {@code ThreadPolicy}. Nothing is persisted.
 */
package me.stella.eidos.data.contract;
