package cl.municipalidad.reservas.controller;

import java.util.List;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import cl.municipalidad.reservas.config.SecurityConfig;
import cl.municipalidad.reservas.service.ReservasService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ReservasController.class)
@Import(SecurityConfig.class)
class ReservasAutorizacionTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ReservasService reservasService;

    @MockitoBean
    private JwtDecoder decoder;

    @Test
    void unVecinoConsultaSusReservas() throws Exception {
        mockToken("vecino", "USER", 42L);

        mvc.perform(get("/api/v1/reservas/usuario/42").header("Authorization", "Bearer vecino"))
                .andExpect(status().isOk());

        verify(reservasService).obtenerReservasPorUsuario(42L);
    }

    @Test
    void unVecinoNoConsultaReservasAjenasNiCambiaEstadosManualmente() throws Exception {
        mockToken("vecino", "USER", 42L);

        mvc.perform(get("/api/v1/reservas/usuario/43").header("Authorization", "Bearer vecino"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/reservas/1/estado").param("nuevoEstado", "CONFIRMADA")
                        .header("Authorization", "Bearer vecino"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(reservasService);
    }

    @Test
    void unVecinoNoCreaUnaReservaConOtroIdDeUsuario() throws Exception {
        mockToken("vecino", "USER", 42L);
        String fecha = LocalDate.now().plusDays(1).format(DateTimeFormatter.ofPattern("dd-MM-yyyy"));

        mvc.perform(post("/api/v1/reservas").header("Authorization", "Bearer vecino")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"idUsuario":43,"idCancha":1,"fechaReserva":"%s","horaInicio":"16:00:00","horaFin":"17:00:00"}
                                """.formatted(fecha)))
                .andExpect(status().isForbidden());

        verifyNoInteractions(reservasService);
    }

    @Test
    void unAdministradorPuedeConsultarYEditarReservas() throws Exception {
        mockToken("admin", "ADMIN", 41L);

        mvc.perform(get("/api/v1/reservas/usuario/42").header("Authorization", "Bearer admin"))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/reservas/1/estado").param("nuevoEstado", "CANCELADA")
                        .header("Authorization", "Bearer admin"))
                .andExpect(status().isOk());

        verify(reservasService).obtenerReservasPorUsuario(42L);
        verify(reservasService).confirmarEstadoReserva(1L, "CANCELADA");
    }

    @Test
    void encargadoSoloLeeYVecinoNoAccedeAlListadoMunicipal() throws Exception {
        mockToken("encargado", "ENCARGADO", 42L);
        mockToken("vecino", "USER", 43L);
        when(reservasService.obtenerReservasMunicipales(0)).thenReturn(new org.springframework.data.domain.SliceImpl<>(List.of()));

        mvc.perform(get("/api/v1/reservas/administracion").header("Authorization", "Bearer encargado"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/reservas/administracion").header("Authorization", "Bearer vecino"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/reservas/administracion/1/cancelar").header("Authorization", "Bearer encargado"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/reservas/1/cancelar").header("Authorization", "Bearer encargado"))
                .andExpect(status().isForbidden());

        verify(reservasService).obtenerReservasMunicipales(0);
        org.mockito.Mockito.verifyNoMoreInteractions(reservasService);
    }

    private void mockToken(String token, String role, Long userId) {
        when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token)
                .header("alg", "HS256").claim("roles", List.of(role)).claim("userId", userId).build());
    }
}
