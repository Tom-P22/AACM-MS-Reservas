package cl.municipalidad.reservas.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

import cl.municipalidad.reservas.client.CanchasClient;
import cl.municipalidad.reservas.client.InventarioClient;
import cl.municipalidad.reservas.dto.request.DtoImplementoRequest;
import cl.municipalidad.reservas.model.ImplementoReservado;
import java.math.BigDecimal;
import cl.municipalidad.reservas.dto.request.DtoReservaRequest;
import cl.municipalidad.reservas.dto.response.DtoCanchaResponse;
import cl.municipalidad.reservas.model.ReservasModel;
import cl.municipalidad.reservas.repository.ReservasRepository;

@ExtendWith(MockitoExtension.class)
class ReservasServiceTest {

    @Mock
    private ReservasRepository reservasRepository;

    @Mock
    private CanchasClient canchasClient;

    @Mock
    private InventarioClient inventarioClient;

    @Mock
    private cl.municipalidad.reservas.client.RestriccionesClient restriccionesClient;

    @Test
    void unaRestriccionImpideGuardarLaReserva() {
        var request = new DtoReservaRequest();
        request.setIdUsuario(7L);
        request.setIdCancha(1);
        request.setFechaReserva(LocalDate.now().plusDays(1));
        request.setHoraInicio(LocalTime.of(10, 0));
        request.setHoraFin(LocalTime.of(11, 0));
        Mockito.doThrow(new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Restricción vigente"))
                .when(restriccionesClient).validar(null, 7L, request.getFechaReserva());

        assertThatThrownBy(() -> reservasService.crearReserva(request))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Restricción vigente");
        verify(reservasRepository, never()).save(any());
    }

    @Test
    void resenaExigeReservaPropiaConfirmadaYTerminada() {
        var reserva = new ReservasModel();
        reserva.setIdUsuario(7L);
        reserva.setIdCancha(12);
        reserva.setFechaReserva(LocalDate.now().plusDays(1));
        reserva.setHoraFin(LocalTime.of(11, 0));
        reserva.setEstadoReserva("CONFIRMADA");
        when(reservasRepository.findById(3L)).thenReturn(Optional.of(reserva));
        assertThatThrownBy(() -> reservasService.canchaParaResena(3L, 4L)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> reservasService.canchaParaResena(3L, 7L)).isInstanceOf(ResponseStatusException.class);

        reserva.setFechaReserva(LocalDate.now().minusDays(1));
        reserva.setEstadoReserva("CANCELADA");
        assertThatThrownBy(() -> reservasService.canchaParaResena(3L, 7L)).isInstanceOf(ResponseStatusException.class);
        reserva.setEstadoReserva("CONFIRMADA");
        assertThat(reservasService.canchaParaResena(3L, 7L)).isEqualTo(12);
    }

    @InjectMocks
    private ReservasService reservasService;

    @Test
    void validaStockPorBloqueYRegistraElMontoPagadoConImplementos() {
        var fecha = LocalDate.now().plusDays(1);
        var hora = LocalTime.of(14, 0);
        var implemento = new DtoImplementoRequest(7L, 2, fecha, hora);
        var cancha = new DtoReservaRequest();
        cancha.setIdCancha(1);
        cancha.setIdUsuario(5L);
        cancha.setFechaReserva(fecha);
        cancha.setHoraInicio(hora);
        cancha.setHoraFin(hora.plusHours(1));
        var ocupada = new ReservasModel();
        ocupada.setEstadoReserva("CONFIRMADA");
        ocupada.getImplementos().add(new ImplementoReservado(7L, "Balón", 2, 2500, fecha, hora));
        when(inventarioClient.consultarCatalogo()).thenReturn(List.of(
                new InventarioClient.Articulo(7L, "Balón", 3, BigDecimal.valueOf(2500))));
        when(reservasRepository.findByImplementoYBloque(7L, fecha, hora)).thenReturn(List.of(ocupada));

        assertThatThrownBy(() -> reservasService.reservarCarrito(List.of(cancha), List.of(implemento)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        verify(reservasRepository, never()).save(any());

        ocupada.setEstadoReserva("CANCELADA");
        var canchaCatalogo = new DtoCanchaResponse();
        canchaCatalogo.setNombre("Cancha municipal");
        canchaCatalogo.setPrecio(15000);
        when(canchasClient.consultarCancha(any(), eq(1))).thenReturn(canchaCatalogo);
        when(reservasRepository.save(any(ReservasModel.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var reserva = reservasService.reservarCarrito(List.of(cancha), List.of(implemento)).getFirst();
        assertThat(reserva.getImplementos()).containsExactly(new ImplementoReservado(7L, "Balón", 2, 2500, fecha, hora));

        reserva.setIdReserva(1L);
        reserva.setFechaCreacion(LocalDateTime.now(ZoneOffset.UTC));
        when(reservasRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(reserva));
        when(reservasRepository.findByCarritoOrderByIdReserva(reserva.getCarrito())).thenReturn(List.of(reserva));
        assertThat(reserva.getPrecioBloque()).isEqualTo(15000);
        reservasService.confirmarPago(1L, 5L, "A0123456789abcdef012345678", null, 10);
        assertThat(reserva.getEstadoReserva()).isEqualTo("CONFIRMADA");
        assertThat(reserva.getMontoPagado()).isEqualTo(18000);
    }

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // Simula Token
    private void mockUsuarioAutenticadoConToken(String nombre, String email) {
        Jwt jwt = Mockito.mock(Jwt.class);
        when(jwt.getClaimAsString("name")).thenReturn(nombre);
        when(jwt.getClaimAsString("email")).thenReturn(email);

        Authentication authentication = Mockito.mock(Authentication.class);
        when(authentication.isAuthenticated()).thenReturn(true);
        when(authentication.getPrincipal()).thenReturn(jwt);

        SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        when(securityContext.getAuthentication()).thenReturn(authentication);
        
        SecurityContextHolder.setContext(securityContext);
    }

    // ── TEST 1: CREAR RESERVA  ──
    @Test
    void crearReserva_debeGuardarReservaCuandoDatosYTokenSonValidos() {
        // Arrange
        DtoReservaRequest request = new DtoReservaRequest();
        request.setIdCancha(10);
        request.setIdUsuario(5L);
        request.setFechaReserva(LocalDate.now().plusDays(1));
        request.setHoraInicio(LocalTime.of(14, 0));
        request.setHoraFin(LocalTime.of(15, 30));

        DtoCanchaResponse canchaMock = new DtoCanchaResponse();
        canchaMock.setIdCancha(10);
        canchaMock.setNombre("Estadio Municipal N°1");

        ReservasModel reservaGuardada = new ReservasModel();
        reservaGuardada.setIdReserva(100L);
        reservaGuardada.setEstadoReserva("PENDIENTE");
        reservaGuardada.setNombreCanchaForaneo("Estadio Municipal N°1");
        reservaGuardada.setCreadoPor("Tomas [tomas@municipalidad.cl]");

        
        mockUsuarioAutenticadoConToken("Tomas", "tomas@municipalidad.cl");

        
        when(canchasClient.consultarCancha(any(), eq(10))).thenReturn(canchaMock);
        when(reservasRepository.save(any(ReservasModel.class))).thenReturn(reservaGuardada);


        ReservasModel resultado = reservasService.crearReserva(request);


        assertThat(resultado).isNotNull();
        assertThat(resultado.getIdReserva()).isEqualTo(100L);
        assertThat(resultado.getEstadoReserva()).isEqualTo("PENDIENTE");
        assertThat(resultado.getNombreCanchaForaneo()).isEqualTo("Estadio Municipal N°1");
        
        verify(canchasClient).consultarCancha(any(), eq(10));
        verify(reservasRepository).save(any(ReservasModel.class));
    }

    // ── TEST 2: FALLO POR HORAS INCONSISTENTES ──
    @Test
    void crearReserva_debeLanzarBadRequestCuandoHoraFinEsMenorOIgualALaDeInicio() {

        DtoReservaRequest request = new DtoReservaRequest();
        request.setIdCancha(10);
        request.setIdUsuario(5L);
        request.setFechaReserva(LocalDate.now().plusDays(1));
        request.setHoraInicio(LocalTime.of(18, 0));
        request.setHoraFin(LocalTime.of(17, 0));

        assertThatThrownBy(() -> reservasService.crearReserva(request))
                .isInstanceOf(ResponseStatusException.class)
                .hasFieldOrPropertyWithValue("status", HttpStatus.BAD_REQUEST)
                .hasMessageContaining("La hora de fin debe ser estrictamente posterior");

        verify(canchasClient, never()).consultarCancha(anyString(), any());
        verify(reservasRepository, never()).save(any());
    }

    // ── TEST 3: FALLO: LA CANCHA NO EXISTE EN EL OTRO MICROSERVICIO ──
    @Test
    void crearReserva_debeLanzarNotFoundCuandoMicroservicioCanchasRetornaNull() {
        // Arrange
        DtoReservaRequest request = new DtoReservaRequest();
        request.setIdCancha(999); // ID inexistente
        request.setIdUsuario(5L);
        request.setFechaReserva(LocalDate.now().plusDays(1));
        request.setHoraInicio(LocalTime.of(10, 0));
        request.setHoraFin(LocalTime.of(11, 0));

        when(canchasClient.consultarCancha(any(), eq(999))).thenReturn(null);

        assertThatThrownBy(() -> reservasService.crearReserva(request))
                .isInstanceOf(ResponseStatusException.class)
                .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND)
                .hasMessageContaining("La cancha especificada no existe");

        verify(reservasRepository, never()).save(any());
    }

    // ── TEST 4: ACTUALIZACIÓN Y CAMBIO DE ESTADO EXITOSO ──
    @Test
    void confirmarEstadoReserva_debeModificarEstadoCorrectamenteCuandoEsValido() {
        // Arrange
        Long reservaId = 1L;
        ReservasModel reservaExistente = new ReservasModel();
        reservaExistente.setIdReserva(reservaId);
        reservaExistente.setEstadoReserva("PENDIENTE");

        when(reservasRepository.findByIdForUpdate(reservaId)).thenReturn(Optional.of(reservaExistente));
        when(reservasRepository.save(any(ReservasModel.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // Act
        ReservasModel resultado = reservasService.confirmarEstadoReserva(reservaId, "CONFIRMADA");

        // Assert
        assertThat(resultado).isNotNull();
        assertThat(resultado.getEstadoReserva()).isEqualTo("CONFIRMADA");
        verify(reservasRepository).findByIdForUpdate(reservaId);
        verify(reservasRepository).save(reservaExistente);
    }

    // ── TEST 5: VALIDACIÓN DE LA CANCHA ESTRELLA CUANDO NO HAY RESERVAS ──
    @Test
    void confirmarPagoRechazaUnaReservaAjena() {
        ReservasModel reserva = new ReservasModel();
        reserva.setIdUsuario(20L);
        reserva.setEstadoReserva("PENDIENTE");
        reserva.setFechaCreacion(LocalDateTime.now(ZoneOffset.UTC));
        reserva.setFechaReserva(LocalDate.now().plusDays(1));
        reserva.setHoraInicio(LocalTime.of(14, 0));
        when(reservasRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(reserva));

        assertThatThrownBy(() -> reservasService.confirmarPago(1L, 10L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
        verify(reservasRepository, never()).save(any());
    }

    @Test
    void confirmarPagoNoConfirmaDosVecesLaMismaReserva() {
        ReservasModel reserva = new ReservasModel();
        reserva.setIdUsuario(20L);
        reserva.setEstadoReserva("PENDIENTE");
        reserva.setFechaCreacion(LocalDateTime.now(ZoneOffset.UTC));
        reserva.setFechaReserva(LocalDate.now().plusDays(1));
        reserva.setHoraInicio(LocalTime.of(14, 0));
        when(reservasRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(reserva));

        reservasService.confirmarPago(1L, 20L);
        assertThat(reserva.getEstadoReserva()).isEqualTo("CONFIRMADA");
        assertThatThrownBy(() -> reservasService.confirmarPago(1L, 20L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        verify(reservasRepository).save(reserva);
    }

    @Test
    void obtenerCanchaEstrella_debeRetornarSinDatosCuandoListaEstaVacia() {
        // Arrange
        LocalDate inicio = LocalDate.now().minusMonths(1);
        LocalDate fin = LocalDate.now();

        when(reservasRepository.findCanchaEstrella(eq(inicio), eq(fin), any(Pageable.class)))
                .thenReturn(Collections.emptyList());

        // Act
        String resultado = reservasService.obtenerCanchaEstrella(inicio, fin);

        // Assert
        assertThat(resultado).isEqualTo("Sin datos");
        verify(reservasRepository).findCanchaEstrella(eq(inicio), eq(fin), eq(PageRequest.of(0, 1)));
    }
    @Test
    void disponibilidadExcluyeBloquesOcupadosYLiberaPendientesVencidas() {
        LocalDate fecha = LocalDate.now().plusDays(1);
        ReservasModel confirmada = new ReservasModel();
        confirmada.setHoraInicio(LocalTime.of(9, 30));
        confirmada.setHoraFin(LocalTime.of(10, 30));
        confirmada.setEstadoReserva("CONFIRMADA");

        ReservasModel vencida = new ReservasModel();
        vencida.setEstadoReserva("PENDIENTE");
        vencida.setHoraInicio(LocalTime.of(11, 0));
        vencida.setHoraFin(LocalTime.of(12, 0));
        vencida.setFechaReserva(fecha);
        vencida.setFechaCreacion(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(16));
        when(reservasRepository.findByIdCanchaAndFechaReserva(1, fecha))
                .thenReturn(java.util.List.of(confirmada, vencida));

        assertThat(reservasService.consultarDisponibilidad(1, fecha))
                .doesNotContain(LocalTime.of(9, 0), LocalTime.of(10, 0))
                .contains(LocalTime.of(8, 0), LocalTime.of(11, 0));
    }

}
