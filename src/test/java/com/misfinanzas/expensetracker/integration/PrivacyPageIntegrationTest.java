package com.misfinanzas.expensetracker.integration;

import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.support.TestUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The privacy notice at {@code /privacidad} is public on the production chain,
 * translated, indexable, and linked from the landing and sign-in pages.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PrivacyPageIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ReceiptExtractionService receiptExtractor;

    private String page(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void anAnonymousVisitorCanReadTheNoticeInSpanish() throws Exception {
        String html = mockMvc.perform(get("/privacidad")).andExpect(status().isOk())
                .andExpect(view().name("privacy")).andReturn().getResponse().getContentAsString();

        assertThat(html)
                .contains("<h1 class=\"page-title\">Privacidad</h1>")
                .contains("Quién es el responsable")
                .contains("Qué datos se guardan y para qué")
                .contains("Fotos de recibos")
                .contains("Dónde están los datos")
                .contains("Quién puede ver los datos")
                .contains("Cookies")
                .contains("Cuánto tiempo se conservan")
                .contains("Tus derechos")
                .contains("Servicio en beta")
                .contains("2026-11-14")
                .contains("JSESSIONID")
                .contains("remember-me")
                .contains("<code>lang</code>")
                .contains("<code>tone</code>")
                .contains("<code>tz</code>")
                .contains("Garante per la protezione dei dati personali");
    }

    @Test
    void theNoticeDescribesPublicSignUpAndTheVerificationEmailInBothLanguages() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("directamente desde la página de registro")
                .contains("un correo con un enlace para confirmarla")
                .contains("(verificación del correo, recuperación de contraseña, aviso de cambio e invitaciones)")
                .contains("el de verificar el correo y el de recuperar la contraseña, a las 24 horas");
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .contains("direttamente dalla pagina di registrazione")
                .contains("un&#39;email con un link per confermarlo")
                .contains("(verifica dell&#39;email, recupero della password, avviso di modifica e inviti)");
    }

    @Test
    void theNoticeListsTheTimeZoneCookieAsTechnicalWithItsContentAndLifetime() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("<code>tz</code>: <span>recuerda la zona horaria de tu navegador (solo su nombre")
                .contains("no guarda nada más; dura 1 año.");
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .contains("<code>tz</code>: <span>ricorda il fuso orario del tuo browser (solo il suo nome")
                .contains("non salva altro; dura 1 anno.");
    }

    @Test
    void theNoticeDescribesTheAuditDetailsTheActivityLogKeeps() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("registro de actividad de las cuentas")
                .contains("alguien se registre con una invitación")
                .contains("guarda solo una referencia a la invitación o a la solicitud, no una copia de ningún nombre")
                .contains("al borrar esa solicitud o esa cuenta el nombre desaparece también de la actividad")
                .contains("Nunca se guardan contraseñas ni enlaces");
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .contains("registro di attività degli account")
                .contains("conserva solo un riferimento all&#39;invito o alla richiesta, non una copia di alcun nome")
                .contains("il nome sparisce anche dall&#39;attività");
    }

    @Test
    void theNoticeExplainsWhatTheContactFormStoresAndHowItIsDeleted() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("Formulario «Quiero usarla»")
                .contains("no se guarda tu dirección IP")
                .contains("No se comparte con terceros")
                .contains("El responsable borra cada solicitud cuando ya no hace falta, o antes si lo pedís")
                .contains("protege los formularios, como el de contacto")
                .contains("limitar los intentos de inicio de sesión, las altas de cuentas y los envíos de formularios")
                .contains("la dirección también queda en los registros del servidor")
                .contains("Sos vos quien elige el medio, WhatsApp o correo")
                .contains("únicamente por el medio que elegiste")
                .contains("Nada se envía de forma automática.");
    }

    @Test
    void theNoticeExplainsThePasswordResetEmailAndWhoReceivesTheAddress() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("Recuperar la contraseña por correo")
                .contains("el correo de tu cuenta se envía a Resend, nuestro proveedor de envío de correo")
                .contains("solo para entregarte el enlace")
                .contains("Si el correo no corresponde a una cuenta, no se guarda nada")
                .contains("caduca a las 24 horas")
                .contains("la dirección IP y el correo escrito se usan en memoria")
                .contains("salvo el envío de las fotos de recibos al proveedor de IA que vos elijas y el de los "
                        + "correos del servicio (verificación del correo, recuperación de contraseña, aviso de cambio e invitaciones) a Resend");
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .contains("Recupero della password via email")
                .contains("l&#39;email del tuo account viene inviata a Resend, il nostro fornitore di invio email")
                .contains("solo per consegnarti il link")
                .contains("Se l&#39;email non corrisponde a un account, non viene salvato nulla")
                .contains("scade dopo 24 ore")
                .contains("l&#39;indirizzo IP e l&#39;email scritta vengono usati in memoria");
    }

    @Test
    void theNoticeCoversThePasswordChangedNoticeAndTheInvitationEmailsAndWhatResendReceives() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("Otros correos del servicio")
                .contains("te mandamos un aviso a la dirección de tu cuenta, también a través de Resend")
                .contains("nunca lleva tu contraseña ni un enlace de acceso")
                .contains("Si el administrador te invita por correo")
                .contains("la dirección se envía a Resend solo para entregarte la invitación")
                .contains("La dirección no se guarda en la aplicación")
                .contains("Resend no recibe nada más: ni contraseñas, ni movimientos, ni categorías, ni fotos de recibos")
                .contains("Al abrir un correo se carga el logo de la aplicación desde nuestro propio servidor")
                .contains("la dirección IP y el programa de correo")
                .contains("igual que al visitar el sitio");
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .contains("Altre email del servizio")
                .contains("ti mandiamo un avviso all&#39;indirizzo del tuo account, sempre tramite Resend")
                .contains("non contiene mai la tua password né un link di accesso")
                .contains("Se l&#39;amministratore ti invita per email")
                .contains("l&#39;indirizzo viene inviato a Resend solo per consegnarti l&#39;invito")
                .contains("L&#39;indirizzo non viene salvato nell&#39;applicazione")
                .contains("Resend non riceve nient&#39;altro: né password, né movimenti, né categorie, né foto degli scontrini")
                .contains("Aprendo un&#39;email si carica il logo dell&#39;applicazione dal nostro server")
                .contains("l&#39;indirizzo IP e il client di posta")
                .contains("come quando visiti il sito");
    }

    @Test
    void anItalianBrowserGetsTheNoticeInItalian() throws Exception {
        assertThat(page(get("/privacidad").header("Accept-Language", "it-IT,it;q=0.9")))
                .contains("lang=\"it\"")
                .contains("<h1 class=\"page-title\">Privacy</h1>")
                .contains("Chi è il titolare")
                .contains("Modulo «Voglio usarla»")
                .contains("Sei tu a scegliere il canale, WhatsApp o email")
                .contains("esclusivamente attraverso il canale che hai scelto")
                .contains("Foto degli scontrini")
                .contains("I tuoi diritti");
    }

    @Test
    void theLanguageCookieWinsOverTheBrowser() throws Exception {
        assertThat(page(get("/privacidad").header("Accept-Language", "es-ES").cookie(new Cookie("lang", "it"))))
                .contains("Chi è il titolare");
    }

    @Test
    void requestsGoThroughTheContactForm() throws Exception {
        assertThat(page(get("/privacidad")))
                .containsPattern("<a href=\"/contacto\">formulario de contacto</a>")
                .doesNotContainIgnoringCase("telegram")
                .doesNotContain("t.me")
                .doesNotContain("administrador que te invitó");
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .containsPattern("<a href=\"/contacto\">modulo di contatto</a>")
                .doesNotContain("amministratore che ti ha invitato");
    }

    @Test
    void aSignedInUserCanOpenItToo() throws Exception {
        assertThat(page(get("/privacidad").with(user(TestUsers.principal(1)))))
                .contains("Quién es el responsable");
    }

    @Test
    void thePageIsIndexableAndHasNoInlineCode() throws Exception {
        assertThat(page(get("/privacidad")))
                .contains("name=\"robots\" content=\"index, follow\"")
                .doesNotContain("noindex")
                .doesNotContainPattern("<script(?![^>]*\\ssrc=)[^>]*>")
                .doesNotContain(" style=\"")
                .doesNotContainPattern("\\son[a-z]+=\"")
                .doesNotContain("class=\"tabbar\"");
    }

    @Test
    void theLandingAndSignInPagesLinkToTheNotice() throws Exception {
        assertThat(page(get("/"))).contains("href=\"/privacidad\"");
        assertThat(page(get("/login"))).contains("href=\"/privacidad\"");
    }

    @Test
    void theSettingsPageLinksToTheNotice() throws Exception {
        assertThat(page(get("/settings").with(user(TestUsers.principal(1))))).contains("href=\"/privacidad\"");
    }

    @Test
    void onlyTheExactPathIsPublic() throws Exception {
        mockMvc.perform(get("/privacidad/extra")).andExpect(status().is3xxRedirection());
    }

    @Test
    void theNoticeCoversAutomaticExpensesAndTheirTokensInEveryLocale() throws Exception {
        String es = page(get("/privacidad"));
        assertThat(es)
                .contains("id=\"privacy-ingest\"")
                .contains("Gastos automáticos")
                .contains("solo se guarda una huella (hash)")
                .contains("se muestra una única vez")
                .contains("marcado como «Por revisar»")
                .contains("clave de idempotencia")
                .contains("Estos datos no se comparten con terceros")
                .contains("Los tokens de acceso, también los revocados, se conservan mientras exista la cuenta");
        assertThat(es.indexOf("id=\"privacy-service-emails\"")).isLessThan(es.indexOf("id=\"privacy-ingest\""));
        assertThat(es.indexOf("id=\"privacy-ingest\"")).isLessThan(es.indexOf("id=\"privacy-where\""));
        assertThat(page(get("/privacidad").cookie(new Cookie("lang", "it"))))
                .contains("Spese automatiche")
                .contains("viene salvata solo un&#39;impronta (hash)")
                .contains("segnata come «Da rivedere»")
                .contains("chiave di idempotenza")
                .contains("Questi dati non vengono condivisi con terzi")
                .contains("anche quelli revocati, vengono conservati finché esiste l&#39;account");
    }
}
