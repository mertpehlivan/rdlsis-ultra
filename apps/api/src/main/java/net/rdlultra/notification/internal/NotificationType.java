package net.rdlultra.notification.internal;

import java.util.Map;

/**
 * Notification types with default delivery (in-app / immediate e-mail) and the sentence used in e-mails and
 * digests. {@code {n}} is replaced by the payload count, {@code {ref}} by the payload reference, {@code {title}}
 * by the payload title. The web app renders its own texts from type + payload.
 */
enum NotificationType {

    INBOX_PENDING(true, false,
            "Gelen kutunuzda onayınızı bekleyen {n} eser var.",
            "{n} works are awaiting your approval in your inbox.",
            "Gələnlər qutunuzda təsdiqinizi gözləyən {n} əsər var."),
    COAUTHOR_CONFIRMATION(true, false,
            "Ortak yazarı olarak eklendiğiniz eseri onaylamanız bekleniyor: {title}",
            "Please confirm your co-authorship of: {title}",
            "Həmmüəllif kimi əlavə edildiyiniz əsəri təsdiqləməyiniz gözlənilir: {title}"),
    PARTICIPANT_CONFIRMATION(true, false,
            "Katılımcı olarak eklendiğiniz kaydı onaylamanız bekleniyor: {title}",
            "Please confirm your participation in: {title}",
            "İştirakçı kimi əlavə edildiyiniz qeydi təsdiqləməyiniz gözlənilir: {title}"),
    JOIN_REQUEST(true, true,
            "Bir araştırmacı kaydınıza eklenmek istiyor: {title}",
            "A researcher asks to be added to your record: {title}",
            "Bir tədqiqatçı qeydinizə əlavə olunmaq istəyir: {title}"),
    HARVEST_FINISHED(true, false,
            "Eser güncellemesi tamamlandı: {n} yeni eser eklendi, {p} eser onayınızı bekliyor.",
            "Publication update finished: {n} works added, {p} awaiting your approval.",
            "Əsərlərin yenilənməsi başa çatdı: {n} əsər əlavə edildi, {p} əsər təsdiqinizi gözləyir."),
    HARVEST_FAILED(true, false,
            "Eser güncellemesi tamamlanamadı; sistem daha sonra yeniden deneyecektir.",
            "The publication update could not be completed; it will be retried later.",
            "Əsərlərin yenilənməsi başa çatmadı; sistem sonra yenidən cəhd edəcəkdir."),
    SUPPORT_REPLY(true, false,
            "{ref} numaralı destek talebiniz yanıtlandı.",
            "Your support request {ref} has been answered.",
            "{ref} nömrəli dəstək sorğunuz cavablandırıldı."),
    SUPPORT_ASSIGNED(true, true,
            "{ref} numaralı destek talebi size atandı.",
            "Support request {ref} has been assigned to you.",
            "{ref} nömrəli dəstək sorğusu Sizə təyin edildi."),
    SUPPORT_NEW_TICKET(true, true,
            "Yeni destek talebi: {ref}",
            "New support request: {ref}",
            "Yeni dəstək sorğusu: {ref}"),
    REPORT_READY(true, false,
            "{title} raporunuz hazır; indirme bağlantısı {n} gün geçerlidir.",
            "Your report {title} is ready; the download link is valid for {n} days.",
            "{title} hesabatınız hazırdır; yükləmə keçidi {n} gün etibarlıdır."),
    SUPPORT_REQUESTER_REPLIED(true, false,
            "{ref} numaralı destek talebine talep sahibi yanıt yazdı.",
            "The requester replied to support request {ref}.",
            "{ref} nömrəli dəstək sorğusuna sorğu sahibi cavab yazdı."),
    /** A system job (agent operation) finished successfully; {title} = operation type, e.g. backup.run. */
    OPS_JOB_DONE(true, false,
            "Sistem işi tamamlandı: {title}",
            "System job finished: {title}",
            "Sistem işi başa çatdı: {title}"),
    /** A system job failed, was cancelled or rolled back, or could not be submitted after approval. */
    OPS_JOB_FAILED(true, true,
            "Sistem işi başarıyla tamamlanamadı: {title}",
            "System job did not complete successfully: {title}",
            "Sistem işi uğurla başa çatmadı: {title}"),
    /** A four-eyes operation (K30) awaits a second administrator's approval (24 h). */
    OPS_APPROVAL_REQUESTED(true, true,
            "İkinci yönetici onayı bekleyen sistem işlemi: {title}",
            "A system operation awaits a second administrator's approval: {title}",
            "İkinci inzibatçının təsdiqini gözləyən sistem əməliyyatı: {title}"),
    /** A release the installation can update to was found by the daily check (O5); {title} = version. */
    OPS_UPDATE_AVAILABLE(true, true,
            "Yeni sürüm kurulmaya hazır: {title}",
            "A new release is ready to install: {title}",
            "Yeni versiya quraşdırılmağa hazırdır: {title}"),
    /** A served TLS certificate expires within 30/14/7/1 days (O6, daily check); {title} = site name, {n} = days left. */
    OPS_CERT_EXPIRING(true, true,
            "TLS sertifikasının süresi {n} gün içinde doluyor: {title}",
            "The TLS certificate expires in {n} days: {title}",
            "TLS sertifikatının müddəti {n} gün ərzində bitir: {title}"),
    /** The automatic (ACME) certificate renewal looks stuck (O6): too close to expiry or the name is not covered. */
    OPS_CERT_RENEWAL_STUCK(true, true,
            "Otomatik sertifika yenilemesi ilerlemiyor: {title}",
            "The automatic certificate renewal is not progressing: {title}",
            "Avtomatik sertifikat yenilənməsi irəliləmir: {title}"),

    OPS_HARDENING_FAILED(true, true,
            "Sertleştirme denetiminde {n} yeni başarısız kontrol: {title}",
            "The hardening audit found {n} new failed check(s): {title}",
            "Sərtləşdirmə auditində {n} yeni uğursuz yoxlama: {title}"),

    OPS_BREAK_GLASS(true, true,
            "Sunucu komut satırından acil erişim işlemi yapıldı: {title}",
            "A break-glass action was taken on the server command line: {title}",
            "Server komanda sətrindən təcili giriş əməliyyatı icra edildi: {title}");

    final boolean defaultInApp;
    final boolean defaultEmail;
    private final Map<String, String> text;

    NotificationType(boolean defaultInApp, boolean defaultEmail, String tr, String en, String az) {
        this.defaultInApp = defaultInApp;
        this.defaultEmail = defaultEmail;
        this.text = Map.of("tr", tr, "en", en, "az", az);
    }

    String sentence(String locale, Map<String, Object> payload) {
        String s = text.getOrDefault(locale, text.get("en"));
        return s.replace("{n}", String.valueOf(payload.getOrDefault("count", "")))
                .replace("{p}", String.valueOf(payload.getOrDefault("pending", "")))
                .replace("{ref}", String.valueOf(payload.getOrDefault("reference", "")))
                .replace("{title}", String.valueOf(payload.getOrDefault("title", "")));
    }

    /**
     * Permission a user needs to receive (and see in preferences) this type; null = everyone. Support-desk types are
     * for support staff (support.manage), system-operation types for operators (platform.ops.manage).
     */
    net.rdlultra.access.Permission audience() {
        return switch (this) {
            case SUPPORT_ASSIGNED, SUPPORT_REQUESTER_REPLIED, SUPPORT_NEW_TICKET -> net.rdlultra.access.Permission.SUPPORT_MANAGE;
            case OPS_JOB_DONE, OPS_JOB_FAILED, OPS_APPROVAL_REQUESTED, OPS_UPDATE_AVAILABLE, OPS_CERT_EXPIRING,
                 OPS_CERT_RENEWAL_STUCK, OPS_HARDENING_FAILED, OPS_BREAK_GLASS -> net.rdlultra.access.Permission.PLATFORM_OPS_MANAGE;
            default -> null;
        };
    }

    static NotificationType parse(String s) {
        try {
            return valueOf(s);
        } catch (IllegalArgumentException e) {
            throw new net.rdlultra.shared.domain.DomainException.Invalid("unknown_notification_type", s);
        }
    }
}
