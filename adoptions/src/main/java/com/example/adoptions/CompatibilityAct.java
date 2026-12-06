package com.example.adoptions;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Prancer Compatibility Act: plain, deterministic Java. However persuasive an
 * applicant is, the model doesn't get a vote here. Models advise, rules decide, and
 * humans approve: the verdicts of the vetting panel go to the shelter manager, but only
 * these rules reject an application on their own.
 */
final class CompatibilityAct {

	private CompatibilityAct() {
	}

	static Screening screen(Vetting vetting, Optional<Dog> dog) {
		var application = vetting.application();
		var violations = new ArrayList<String>();
		if (dog.isEmpty()) {
			violations.add("Pooch Palace has no dog named '%s'".formatted(application.dogName()));
		}
		else if (dog.get().owner() != null) {
			violations.add("%s has already been adopted".formatted(dog.get().name()));
		}
		if (dog.isPresent() && dog.get().name().equalsIgnoreCase("Prancer")) {
			violations.addAll(prancerRules(application));
		}
		return new Screening(application, dog.map(Dog::id).orElse(-1), vetting.assessments(), List.copyOf(violations));
	}

	private static List<String> prancerRules(AdoptionApplication application) {
		var violations = new ArrayList<String>();
		if (application.hasCats()) {
			violations.add("Section 1: Prancer may not live with cats. Prancer has opinions about cats.");
		}
		if (application.wearsHats()) {
			violations.add("Section 2: Prancer may not live with hats, or with people who wear them.");
		}
		if (application.hasChildren()) {
			violations.add("Section 3: Prancer hates children. This is not negotiable, or reversible.");
		}
		return violations;
	}

}
