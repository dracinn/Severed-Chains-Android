package legend.game.posestudio;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Holds the saved authoring state and gates replacement on a successful Save or explicit Discard. */
final class DocumentTransition<T> {
  enum Choice { SAVE, DISCARD, CANCEL }

  private T saved;

  void saved(final T state) {
    this.saved = state;
  }

  boolean dirty(final T state) {
    return !Objects.equals(this.saved, state);
  }

  boolean allow(final T state, final Supplier<Choice> ask, final BooleanSupplier save) {
    if(!this.dirty(state)) {
      return true;
    }
    return switch(ask.get()) {
      case SAVE -> save.getAsBoolean();
      case DISCARD -> true;
      case CANCEL -> false;
    };
  }
}
