package net.rdlultra.support;

import java.util.UUID;

/** Events of the support module (consumed by the notification centre). */
public final class SupportEvents {

    private SupportEvents() {
    }

    /** Staff posted a public reply to a ticket of a signed-in requester. */
    public record TicketReplied(UUID ticketId, String reference, UUID requesterUserId) {
    }

    /** A ticket was assigned to a staff member. */
    public record TicketAssigned(UUID ticketId, String reference, UUID assigneeUserId) {
    }

    /** A ticket became visible to support staff (portal ticket created, or contact-form address verified). */
    public record TicketCreated(UUID ticketId, String reference, UUID requesterUserId) {
    }

    /** The requester added a message to a ticket that has an assignee. */
    public record RequesterReplied(UUID ticketId, String reference, UUID assigneeUserId) {
    }
}
