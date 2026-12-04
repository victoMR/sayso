package mx.vozpagos.storage;

/** Para pruebas de otros paquetes: el registro de fallas de guardado es de todo el proceso. */
public final class StorageTestSupport {

    private StorageTestSupport() {
    }

    public static void forgetFailures() {
        DurableFiles.reset();
    }
}
