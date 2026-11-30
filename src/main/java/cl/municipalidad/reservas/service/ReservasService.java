package cl.municipalidad.reservas.service;

import cl.municipalidad.reservas.client.CanchasClient;
import cl.municipalidad.reservas.client.InventarioClient;
import cl.municipalidad.reservas.client.RestriccionesClient;
import cl.municipalidad.reservas.dto.request.DtoImplementoRequest;
import cl.municipalidad.reservas.model.ImplementoReservado;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.Comparator;
import cl.municipalidad.reservas.dto.request.DtoReservaRequest;
import cl.municipalidad.reservas.dto.response.DtoCanchaResponse;
import cl.municipalidad.reservas.model.ReservasModel;
import cl.municipalidad.reservas.repository.ReservasRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.stream.IntStream;
import java.util.List;

@Slf4j
@Service
public class ReservasService {

    private static final ZoneId HORARIO_MUNICIPAL = ZoneId.of("America/Santiago");

    private final ReservasRepository reservasRepository;
    private final CanchasClient canchasClient;

    private final InventarioClient inventarioClient;

    private final RestriccionesClient restriccionesClient;

    public ReservasService(ReservasRepository reservasRepository, CanchasClient canchasClient, InventarioClient inventarioClient, RestriccionesClient restriccionesClient) {
        this.reservasRepository = reservasRepository;
        this.canchasClient = canchasClient;
        this.inventarioClient = inventarioClient;
        this.restriccionesClient = restriccionesClient;
    }

    @Transactional(readOnly = true)
    public Integer canchaParaResena(Long reservaId, Long usuarioId) {
        var reserva = reservasRepository.findById(reservaId).filter(item -> item.getIdUsuario().equals(usuarioId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "La reserva no está disponible."));
        if (!"CONFIRMADA".equals(reserva.getEstadoReserva()) || inicioUtc(reserva.getFechaReserva(), reserva.getHoraFin())
                .isAfter(LocalDateTime.now(ZoneOffset.UTC))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Puedes evaluar una reserva confirmada una vez terminado el bloque.");
        }
        return reserva.getIdCancha();
    }

    public List<LocalTime> consultarDisponibilidad(Integer idCancha, LocalDate fecha) {
        LocalDateTime ahora = LocalDateTime.now(ZoneOffset.UTC);
        List<ReservasModel> reservas = reservasRepository.findByIdCanchaAndFechaReserva(idCancha, fecha);
        return IntStream.rangeClosed(8, 21)
                .mapToObj(hora -> LocalTime.of(hora, 0))
                .filter(hora -> inicioUtc(fecha, hora).isAfter(ahora))
                .filter(hora -> !horarioOcupado(reservas, hora, hora.plusHours(1), ahora))
                .toList();
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public ReservasModel crearReserva(DtoReservaRequest request) {
        log.info("Iniciando proceso de creación de reserva para el usuario ID: {} en cancha ID: {}", 
                request.getIdUsuario(), request.getIdCancha());


        if (request.getHoraFin().isBefore(request.getHoraInicio()) || request.getHoraFin().equals(request.getHoraInicio())) {
            log.warn("Intento de reserva fallido: La hora de fin ({}) es anterior o igual a la de inicio ({})", 
                    request.getHoraFin(), request.getHoraInicio());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, 
                    "La hora de fin debe ser estrictamente posterior a la hora de inicio.");
        }

        LocalDateTime ahora = LocalDateTime.now(ZoneOffset.UTC);
        if (!inicioUtc(request.getFechaReserva(), request.getHoraInicio()).isAfter(ahora)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El bloque debe comenzar en el futuro");
        }

        String token = null;
        try {
            ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attributes != null) {
                HttpServletRequest httpRequest = attributes.getRequest();
                token = httpRequest.getHeader("Authorization");
            }
        } catch (Exception e) {
            log.warn("No se pudo extraer el encabezado Authorization de la petición actual: {}", e.getMessage());
        }


        restriccionesClient.validar(token, request.getIdUsuario(), request.getFechaReserva());
        DtoCanchaResponse canchaDto = canchasClient.consultarCancha(token, request.getIdCancha());
        
        if (canchaDto == null || Boolean.FALSE.equals(canchaDto.getActivo())) {
            log.error("Reserva rechazada: La cancha con ID {} no existe en el sistema central.", request.getIdCancha());
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "La cancha especificada no existe.");
        }

        if (request.getPrecioEsperado() != null && !request.getPrecioEsperado().equals(canchaDto.getPrecio())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cambió el precio de la cancha. Actualiza el catálogo.");
        }

        var reservasDelDia = reservasRepository.findByIdCanchaAndFechaReserva(request.getIdCancha(), request.getFechaReserva());
        if (horarioOcupado(reservasDelDia, request.getHoraInicio(), request.getHoraFin(), LocalDateTime.now(ZoneOffset.UTC))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El horario ya no está disponible");
        }

        ReservasModel nuevaReserva = new ReservasModel();
        nuevaReserva.setIdCancha(request.getIdCancha());
        nuevaReserva.setIdUsuario(request.getIdUsuario());
        nuevaReserva.setFechaReserva(request.getFechaReserva());
        nuevaReserva.setHoraInicio(request.getHoraInicio());
        nuevaReserva.setHoraFin(request.getHoraFin());
        nuevaReserva.setEstadoReserva("PENDIENTE");
        nuevaReserva.setNombreCanchaForaneo(canchaDto.getNombre());
        nuevaReserva.setCupon(request.getCupon());
        nuevaReserva.setPrecioBloque(canchaDto.getPrecio());

       
        nuevaReserva.setCreadoPor(obtenerInfoUsuarioLog());

        ReservasModel guardada = reservasRepository.save(nuevaReserva);
        log.info("Reserva creada con éxito. ID Asignado: {} Estado: {}", guardada.getIdReserva(), guardada.getEstadoReserva());
        
        return guardada;
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public List<ReservasModel> reservarCarrito(List<DtoReservaRequest> solicitudes, List<DtoImplementoRequest> implementos) {
        var carrito = java.util.UUID.randomUUID().toString();
        var equipamiento = prepararImplementos(implementos);
        var reservas = solicitudes.stream()
                .sorted(java.util.Comparator.comparing(DtoReservaRequest::getIdCancha)
                        .thenComparing(DtoReservaRequest::getFechaReserva)
                        .thenComparing(DtoReservaRequest::getHoraInicio))
                .map(solicitud -> {
                    var reserva = crearReserva(solicitud);
                    reserva.setCarrito(carrito);
                    return reserva;
                })
                .toList();
        for (var implemento : equipamiento) {
            var bloque = reservas.stream().filter(reserva ->
                    reserva.getFechaReserva().equals(implemento.fecha())
                    && reserva.getHoraInicio().equals(implemento.hora())).findFirst().orElse(reservas.get(0));
            bloque.getImplementos().add(implemento);
        }
        return reservas;
    }

    private record BloqueImplemento(Long id, LocalDate fecha, LocalTime hora) {}

    private List<ImplementoReservado> prepararImplementos(List<DtoImplementoRequest> solicitudes) {
        if (solicitudes.isEmpty()) return List.of();
        var catalogo = inventarioClient.consultarCatalogo();
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        var bloques = new HashSet<BloqueImplemento>();
        return solicitudes.stream().sorted(Comparator.comparing(DtoImplementoRequest::idImplemento)
                .thenComparing(DtoImplementoRequest::fecha).thenComparing(DtoImplementoRequest::hora))
                .map(solicitud -> {
                    var hora = solicitud.hora();
                    if (hora.getHour() < 8 || hora.getHour() > 21 || !hora.equals(LocalTime.of(hora.getHour(), 0))
                            || !inicioUtc(solicitud.fecha(), hora).isAfter(ahora)
                            || !bloques.add(new BloqueImplemento(solicitud.idImplemento(), solicitud.fecha(), hora))) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El bloque del implemento no es válido.");
                    }
                    var articulo = catalogo.stream().filter(item -> solicitud.idImplemento().equals(item.id())
                            && item.precio() != null && item.precio().signum() >= 0 && item.stockDisponible() != null)
                            .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                    "El implemento ya no está disponible en el catálogo."));
                    var ocupados = reservasRepository.findByImplementoYBloque(articulo.id(), solicitud.fecha(), hora)
                            .stream().filter(reserva -> "CONFIRMADA".equals(reserva.getEstadoReserva()) || pendienteVigente(reserva, ahora))
                            .flatMap(reserva -> reserva.getImplementos().stream())
                            .filter(item -> articulo.id().equals(item.idImplemento()) && solicitud.fecha().equals(item.fecha())
                                    && hora.equals(item.hora()))
                            .mapToLong(ImplementoReservado::cantidad).sum();
                    if (solicitud.cantidad() + ocupados > articulo.stockDisponible()) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya no hay suficiente stock para ese bloque.");
                    }
                    return new ImplementoReservado(articulo.id(), articulo.nombre(), solicitud.cantidad(),
                            articulo.precio().setScale(0, RoundingMode.HALF_UP).intValueExact(), solicitud.fecha(), hora);
                }).toList();
    }

    @Transactional
    public ReservasModel confirmarEstadoReserva(Long id, String nuevoEstado) {
        log.info("Cambiando estado de reserva ID: {} a -> {}", id, nuevoEstado);
        
        ReservasModel reserva = reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada"));

        String estadoNormalizado = nuevoEstado.toUpperCase();
        if (!estadoNormalizado.equals("PENDIENTE") && !estadoNormalizado.equals("CONFIRMADA") && !estadoNormalizado.equals("CANCELADA")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Estado de reserva no válido");
        }

        reserva.setEstadoReserva(estadoNormalizado);
        return reservasRepository.save(reserva);
    }

    @Transactional
    public void confirmarPago(Long id, Long idUsuario) {
        confirmarPago(id, idUsuario, null, null);
    }

    @Transactional
    public void confirmarPago(Long id, Long idUsuario, String referenciaPago, Integer montoPorBloque) {
        confirmarPago(id, idUsuario, referenciaPago, montoPorBloque, null);
    }

    @Transactional
    public void confirmarPago(Long id, Long idUsuario, String referenciaPago, Integer montoPorBloque, Integer descuento) {
        ReservasModel reserva = reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada"));
        if (idUsuario != null && !idUsuario.equals(reserva.getIdUsuario())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La reserva pertenece a otro usuario");
        }
        boolean usaTarifasDeReserva = montoPorBloque == null && descuento != null;
        if (reserva.getCarrito() != null && (referenciaPago == null ||
                (!usaTarifasDeReserva && (montoPorBloque == null || montoPorBloque <= 0)))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El carrito se confirma con un pago de Webpay.");
        }
        var bloques = reserva.getCarrito() == null ? List.of(reserva) : reservasRepository.findByCarritoOrderByIdReserva(reserva.getCarrito());
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        for (var bloque : bloques) {
            if (referenciaPago != null && referenciaPago.equals(bloque.getReferenciaPago())) continue;
            if (!pendienteVigente(bloque, ahora)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Todos los bloques deben estar pendientes de pago.");
            }
            bloque.setEstadoReserva("CONFIRMADA");
            bloque.setReferenciaPago(referenciaPago);
            Integer cobroBloque = montoPorBloque;
            if (usaTarifasDeReserva) {
                Integer precio = bloque.getPrecioBloque();
                if (precio == null || precio <= 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "El bloque no tiene una tarifa registrada.");
                }
                cobroBloque = precio - (int) Math.round(precio * (descuento / 100.0));
            }
            if (!bloque.getImplementos().isEmpty() && (cobroBloque == null || descuento == null)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Falta el detalle del pago del equipamiento.");
            }
            if (cobroBloque != null) {
                int total = cobroBloque;
                for (var implemento : bloque.getImplementos()) {
                    int unitario = implemento.precioUnitario() - (int) Math.round(implemento.precioUnitario() * (descuento / 100.0));
                    total = Math.addExact(total, Math.multiplyExact(implemento.cantidad(), unitario));
                }
                bloque.setMontoPagado(total);
            }
            reservasRepository.save(bloque);
        }
    }

    public Integer contarReservasPorRango(LocalDate inicio, LocalDate fin) {
        Integer conteo = reservasRepository.countByFechaReservaBetween(inicio, fin);
        return conteo != null ? conteo : 0;
    }

    public String obtenerCanchaEstrella(LocalDate inicio, LocalDate fin) {
        List<String> resultados = reservasRepository.findCanchaEstrella(inicio, fin, PageRequest.of(0, 1));
        
        if (resultados != null && !resultados.isEmpty() && resultados.get(0) != null) {
            return resultados.get(0);
        }
        return "Sin datos";
    }

    private String obtenerInfoUsuarioLog() {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof Jwt jwt) {
                String nombre = jwt.getClaimAsString("name");
                String correo = jwt.getClaimAsString("email");
                
                nombre = (nombre != null) ? nombre : auth.getName();
                correo = (correo != null) ? correo : "sin-correo";
                
                return String.format("%s [%s]", nombre, correo);
            }
        } catch (Exception e) {
            log.warn("No se pudo extraer la info del usuario", e);
        }
        return "Usuario del Sistema"; 
    }

    @Transactional
    public void cancelarPropia(Long id, String idUsuario) {
        ReservasModel reserva = reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada"));
        if (!reserva.getIdUsuario().toString().equals(idUsuario)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La reserva pertenece a otro usuario");
        }
        cancelarBloque(reserva);
    }

    @Transactional
    public void cancelarAdministrativamente(Long id) {
        cancelarBloque(reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada")));
    }

    private void cancelarBloque(ReservasModel reserva) {
        if ("CANCELADA".equals(reserva.getEstadoReserva())) return;
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        boolean confirmadaFutura = "CONFIRMADA".equals(reserva.getEstadoReserva())
                && inicioUtc(reserva.getFechaReserva(), reserva.getHoraInicio()).isAfter(ahora);
        if (!confirmadaFutura && !pendienteVigente(reserva, ahora)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El bloque ya no se puede cancelar.");
        }
        reserva.setEstadoReserva("CANCELADA");
    }

    private boolean horarioOcupado(List<ReservasModel> reservas, LocalTime inicio, LocalTime fin, LocalDateTime ahora) {
        return reservas.stream().anyMatch(reserva ->
                reserva.getHoraInicio().isBefore(fin) && reserva.getHoraFin().isAfter(inicio)
                && ("CONFIRMADA".equals(reserva.getEstadoReserva()) || pendienteVigente(reserva, ahora)));
    }

    private boolean pendienteVigente(ReservasModel reserva, LocalDateTime ahora) {
        return "PENDIENTE".equals(reserva.getEstadoReserva())
                && reserva.getFechaCreacion() != null
                && reserva.getFechaCreacion().plusMinutes(15).isAfter(ahora)
                && inicioUtc(reserva.getFechaReserva(), reserva.getHoraInicio()).isAfter(ahora)
                && reserva.getImplementos().stream().allMatch(item -> inicioUtc(item.fecha(), item.hora()).isAfter(ahora));
    }

    private LocalDateTime inicioUtc(LocalDate fecha, LocalTime inicio) {
        return fecha.atTime(inicio).atZone(HORARIO_MUNICIPAL).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Slice<ReservasModel> obtenerReservasMunicipales(int pagina) {
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        return reservasRepository.findAllByOrderByIdReservaDesc(org.springframework.data.domain.PageRequest.of(pagina, 30))
                .map(reserva -> estadoVisible(reserva, ahora));
    }

    public long contarConfirmadas() {
        return reservasRepository.countByEstadoReserva("CONFIRMADA");
    }

    public List<ReservasModel> obtenerReservasPorUsuario(Long idUsuario) {
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        return reservasRepository.findByIdUsuario(idUsuario).stream()
                .map(reserva -> estadoVisible(reserva, ahora)).toList();
    }

    private ReservasModel estadoVisible(ReservasModel reserva, LocalDateTime ahora) {
        if (!"PENDIENTE".equals(reserva.getEstadoReserva()) || pendienteVigente(reserva, ahora)) return reserva;
        return new ReservasModel(reserva.getIdReserva(), reserva.getIdCancha(), reserva.getIdUsuario(),
                reserva.getFechaReserva(), reserva.getHoraInicio(), reserva.getHoraFin(), "VENCIDA",
                reserva.getNombreCanchaForaneo(), reserva.getReferenciaPago(), reserva.getCupon(),
                reserva.getCarrito(), reserva.getMontoPagado(), reserva.getPrecioBloque(), reserva.getImplementos(),
                reserva.getFechaCreacion(), reserva.getCreadoPor());
    }
}
