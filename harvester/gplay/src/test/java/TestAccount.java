import com.aurora.gplayapi.data.models.AuthData;
import com.aurora.gplayapi.data.providers.DeviceInfoProvider;
import com.aurora.gplayapi.network.IHttpClient;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.Properties;

// The pinned library exposes its offline fixture constructors only to Java.
final class TestAccount {
    static AuthData create() throws IOException {
        var props = new Properties();
        try (var in = TestAccount.class.getResourceAsStream("/device.properties")) {
            props.load(in);
        }
        var account = new AuthData("test@example.invalid");
        account.setDeviceInfoProvider$lib_release(new DeviceInfoProvider(props, "en_US"));
        return account;
    }

    static IHttpClient rejectUnexpectedCalls() {
        return (IHttpClient) Proxy.newProxyInstance(TestAccount.class.getClassLoader(),
            new Class<?>[] {IHttpClient.class}, (proxy, method, args) -> {
                throw new AssertionError(method.getName());
            });
    }
}
