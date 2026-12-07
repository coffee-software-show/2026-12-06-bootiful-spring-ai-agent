package com.example.assistant;

// the run ends here: the screening (or the manager) said no
class AdoptionRejectedException extends RuntimeException {

    private final Screening screening;

    AdoptionRejectedException(Screening screening) {
        super("adoption of %s rejected: %s".formatted(
                screening.application().dog() == null ? null : screening.application().dog().name(),
                String.join(", ", screening.problems())));
        this.screening = screening;
    }

    Screening screening() {
        return this.screening;
    }
}
