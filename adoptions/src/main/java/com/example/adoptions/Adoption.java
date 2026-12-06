package com.example.adoptions;

import java.time.Instant;
import java.util.List;

// The types that flow through the adoption graph. Each node takes the output of the
// previous one, so the compiler checks the wiring, and each one is a record so that
// checkpoints can serialize it.

/**
 * What the intake agent extracts from the free text of an application.
 */
record AdoptionApplication(String applicantName, String dogName, String home, boolean hasCats, boolean wearsHats,
		boolean hasChildren, String otherDetails) {

	String describe() {
		return """
				Applicant: %s
				Dog requested: %s
				Home: %s
				Has cats: %s
				Wears hats: %s
				Has children: %s
				Other details: %s
				""".formatted(this.applicantName, this.dogName, this.home, this.hasCats, this.wearsHats,
				this.hasChildren, this.otherDetails);
	}

}

enum Verdict {

	PASS, CONCERN, FAIL

}

/**
 * The opinion of one member of the vetting panel.
 */
record Assessment(String reviewer, Verdict verdict, String notes) {
}

/**
 * The application, with the opinions of the vetting panel.
 */
record Vetting(AdoptionApplication application, List<Assessment> assessments) {
}

/**
 * The vetting, checked against the Prancer Compatibility Act.
 */
record Screening(AdoptionApplication application, int dogId, List<Assessment> assessments,
		List<String> violations) {

	boolean passed() {
		return this.violations.isEmpty();
	}

}

/**
 * What the shelter manager is asked, when the run pauses for approval.
 */
record ApprovalRequest(String adoptionId, String applicant, String dog, List<Assessment> assessments,
		String question) {
}

/**
 * What the shelter manager answers, to resume the run.
 */
record ManagerDecision(boolean approved, String manager, String comment) {
}

record Approval(Screening screening, ManagerDecision decision) {
}

/**
 * Sent to Prancer's agent, over A2A.
 */
record NegotiationRequest(String applicantName, String home, boolean hasCats, boolean wearsHats,
		boolean hasChildren, String otherDetails) {

	static NegotiationRequest of(AdoptionApplication application) {
		return new NegotiationRequest(application.applicantName(), application.home(), application.hasCats(),
				application.wearsHats(), application.hasChildren(), application.otherDetails());
	}

}

/**
 * What Prancer's agent comes back with, over A2A.
 */
record Terms(boolean accepted, List<String> conditions, String statement) {

	static Terms notRequired() {
		return new Terms(true, List.of(), "This dog has no representation. Lucky you.");
	}

}

record Negotiation(Approval approval, Terms terms) {

	AdoptionApplication application() {
		return this.approval.screening().application();
	}

}

/**
 * The winner of the pickup race.
 */
record PickupOption(String provider, Instant when) {
}

record Scheduled(Negotiation negotiation, PickupOption pickup) {
}

/**
 * Why an application ended without a dog.
 */
record Rejection(String applicant, String dog, List<String> reasons) {
}

/**
 * The output of the whole adoption graph.
 */
record AdoptionOutcome(boolean adopted, String applicant, String dog, List<String> reasons, Terms terms,
		PickupOption pickup, String letter) {

	static AdoptionOutcome rejected(Rejection rejection) {
		return new AdoptionOutcome(false, rejection.applicant(), rejection.dog(), rejection.reasons(), null, null,
				null);
	}

}
