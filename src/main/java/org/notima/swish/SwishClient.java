package org.notima.swish;


import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.MalformedURLException;
import java.net.URL;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Scanner;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;


public class SwishClient {	
	private String BASE_URL_PRODUCTION;
	private String BASE_URL_TEST;

	private String URL_PAYMENTREQUESTS_V1;
	private String URL_PAYMENTREQUESTS_V2;	
	
	private boolean test = false;
	private KeyStore keyStore;
	private String keyStorePassword;
	private KeyStore trustStore;
	private KeyManagerFactory keyStoreManagerFactory;
	private TrustManagerFactory trustStoreManagerFactory;
	private Gson gson;


	private String PAYEE_ALIAS;
	
	public String errMess = null;
	
	public String getPayee() {
		return this.PAYEE_ALIAS;
	}
	private Properties loadConfig() throws IOException {
	    Properties props = new Properties();

	    try (InputStream in =
	            getClass().getClassLoader().getResourceAsStream("swish.properties")) {

	        if (in == null) {
	            throw new IllegalStateException("Missing config: swish.properties");
	        }
	        props.load(in);
	    }

	    return props;
	}

	public SwishClient() throws UnrecoverableKeyException, NoSuchAlgorithmException, CertificateException,
			FileNotFoundException, KeyStoreException, SwishException, IOException {

		Properties cfg = loadConfig();

		String certFile = cfg.getProperty("swish.cert.file");
		String certPwd = cfg.getProperty("swish.cert.password");

		String caCertFile = cfg.getProperty("swish.ca.cert.file");
		String caCertPwd = cfg.getProperty("swish.ca.cert.password");
		String payeeAlias = cfg.getProperty("payee_alias");
		String baseUrlProd = cfg.getProperty("base_url_prod");
		String baseUrlTest = cfg.getProperty("base_url_test");
		String urlPaymentRequest_v1 = cfg.getProperty("url_paymentrequests_v1");
		String urlPaymentRequest_v2 = cfg.getProperty("url_paymentrequests_v2");
		
		this.test = Boolean.parseBoolean(cfg.getProperty("swish.test", "false"));

		if (certFile == null || caCertFile == null) {
			throw new IllegalStateException("Certificate files not configured");
		}

		// Load client certificate (PKCS12)
		InputStream certInputStream = getClass().getClassLoader().getResourceAsStream(certFile);
		if (certInputStream == null) {
			throw new IllegalStateException("Missing resource: " + certFile);
		}

		KeyStore keyStore = KeyStore.getInstance("PKCS12");
		keyStore.load(certInputStream, certPwd.toCharArray());

		// Load CA truststore
		InputStream caInputStream = getClass().getClassLoader().getResourceAsStream(caCertFile);
		if (caInputStream == null) {
			throw new IllegalStateException("Missing resource: " + caCertFile);
		}

		KeyStore trustStore = KeyStore.getInstance("PKCS12");
		trustStore.load(caInputStream, caCertPwd.toCharArray());

		this.keyStore = keyStore;
		this.keyStorePassword = certPwd;
		this.trustStore = trustStore;
		this.PAYEE_ALIAS = payeeAlias;
		this.BASE_URL_PRODUCTION = baseUrlProd;
		this.BASE_URL_TEST = baseUrlTest;
		this.URL_PAYMENTREQUESTS_V1 = urlPaymentRequest_v1;
		this.URL_PAYMENTREQUESTS_V2 = urlPaymentRequest_v2;
		
		this.gson = new GsonBuilder().setPrettyPrinting().create();
		

		initKeyStores();
	}

	
	public static String generateInstructionUUID() {
		Random r = new Random();
        StringBuffer sb = new StringBuffer();
        while(sb.length() < 32){
            sb.append(Integer.toHexString(r.nextInt()));
        }

        return sb.toString().substring(0, 32).toUpperCase();
	}

	public SwishClient(KeyStore keyStore, String keyStorePassword, KeyStore trustStore) throws SwishException, UnrecoverableKeyException, NoSuchAlgorithmException, CertificateException, FileNotFoundException, KeyStoreException, IOException {
		this(false, keyStore, keyStorePassword, trustStore);
	}
	
	/**
	 * @param test Whether or not the test url should be used.
	 * @throws SwishException
	 * @throws IOException
	 * @throws KeyStoreException
	 * @throws FileNotFoundException
	 * @throws CertificateException
	 * @throws NoSuchAlgorithmException
	 * @throws UnrecoverableKeyException
	 */
	public SwishClient(boolean test, KeyStore keyStore, String keyStorePassword, KeyStore trustStore) throws SwishException, UnrecoverableKeyException, NoSuchAlgorithmException, CertificateException, FileNotFoundException, KeyStoreException, IOException {
		this.test = test;
		this.keyStore = keyStore;
		this.keyStorePassword = keyStorePassword;
		this.trustStore = trustStore;
		this.gson = new GsonBuilder().setPrettyPrinting().create();
		initKeyStores();
	}

	private void initKeyStores() throws UnrecoverableKeyException, NoSuchAlgorithmException, CertificateException, FileNotFoundException, KeyStoreException, IOException {
		/*keyStore = KeyStore.getInstance("pkcs12");
		keyStore.load(new FileInputStream(certPath), certPass.toCharArray());*/
		keyStoreManagerFactory = KeyManagerFactory.getInstance("SunX509");
		keyStoreManagerFactory.init(keyStore, keyStorePassword.toCharArray());
		
		/*FileInputStream str = new FileInputStream(cacertPath);
		trustStore = KeyStore.getInstance("JKS");
		trustStore.load(str, cacertPass.toCharArray());*/
		trustStoreManagerFactory = TrustManagerFactory
				.getInstance("SunX509");
		trustStoreManagerFactory.init(trustStore);
	}
	
	/**
	 * Send a payment request in order to receive a payment.
	 * @param request Payment request.
	 * @return url, used to check payment status.
	 * @throws SwishException
	 */
	public SwishResponseHeaders sendPaymentRequest(PaymentRequest request, String instructionUUID) throws SwishException {
		SSLSocketFactory defaultSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
		SwishResponseHeaders responseHeaders = null;
		URL url;
		try {
			url = new URL(getBaseUrl() + URL_PAYMENTREQUESTS_V2 + instructionUUID);
			String paymentRequestJson = gson.toJson(request);
			HttpsURLConnection.setDefaultSSLSocketFactory(getSSLContext().getSocketFactory());
			HttpsURLConnection conn = openConnection(url, "PUT");
			addBodyToConnection(conn, paymentRequestJson);
			int responseCode = conn.getResponseCode();
			if (responseCode ==  HttpsURLConnection.HTTP_CREATED) {
			    responseHeaders = getResponseHeaders(conn);		
			} else {
				HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory);
				errMess =getErrorBodyFromConnection(conn);
				conn.disconnect();	
				throw new SwishException(String.format("Response from %s:\n%s", url.toString(), getErrorBodyFromConnection(conn)));
			}
			HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory);
			conn.disconnect();
			return responseHeaders;
		} catch (Exception e) {
			HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory);
			throw new SwishException("Payment request failed", e);
		}
	}
	public void cancelPaymentRequest(String id) throws SwishException {
	    try {
	        String url = getBaseUrl() + URL_PAYMENTREQUESTS_V1 + id;

	        OkHttpClient client = buildMtlsOkHttpClient();

	        String patchBody = "[{\"op\":\"replace\",\"path\":\"/status\",\"value\":\"cancelled\"}]";

	        MediaType JSON_PATCH = MediaType.parse("application/json-patch+json");
	        RequestBody body = RequestBody.create(JSON_PATCH, patchBody);

	        Request request = new Request.Builder()
	                .url(url)
	                .patch(body)
	                .build();

	        try (Response resp = client.newCall(request).execute()) {
	            if (!resp.isSuccessful()) {
	                String err = resp.body() != null ? resp.body().string() : "";
	                throw new SwishException("Cancel failed: " + resp.code() + " " + err);
	            }
	        }
	    } catch (Exception e) {
	        throw new SwishException("Cancel payment request failed", e);
	    }
	}


	private OkHttpClient buildMtlsOkHttpClient() throws Exception {
	    SSLContext sslContext = getSSLContext();
	    SSLSocketFactory sslSocketFactory = sslContext.getSocketFactory();

	    // Extract the X509TrustManager from your TrustManagerFactory
	    TrustManager[] tms = trustStoreManagerFactory.getTrustManagers();
	    X509TrustManager x509Tm = null;
	    for (TrustManager tm : tms) {
	        if (tm instanceof X509TrustManager) {
	            x509Tm = (X509TrustManager) tm;
	            break;
	        }
	    }
	    if (x509Tm == null) {
	        throw new IllegalStateException("No X509TrustManager found");
	    }

	    return new OkHttpClient.Builder()
	            .sslSocketFactory(sslSocketFactory, x509Tm)
	            .build();
	}
	
	private SwishResponseHeaders getResponseHeaders(HttpsURLConnection conn) {
		Map<String, List<String>> hdrs = conn.getHeaderFields();
		String location = hdrs.get("Location").get(0);
		String requestToken = null;
		if(hdrs.get("PaymentRequestToken") != null)
			requestToken = hdrs.get("PaymentRequestToken").get(0);
		return new SwishResponseHeaders(location, requestToken);
	}
	/**
	 * Get Swish api URL
	 * @return either test or production URL depending on if this object is in test mode or not.
	 */
	private String getBaseUrl() {
		String url = test ? BASE_URL_TEST : BASE_URL_PRODUCTION;
		return url;
	}
	
	/**
	 * @param url url, used to check payment status
	 * @return Payment response containing status an payment information.
	 */
	public SwishPayment retrievePayment(String url) throws SwishException, MalformedURLException {
		return retrievePayment(new URL(url));
	}
	
	public SwishPayment retrievePayment(URL url) throws SwishException {
		SSLSocketFactory defaultSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
		try {
			HttpsURLConnection.setDefaultSSLSocketFactory(getSSLContext().getSocketFactory());
			
			HttpsURLConnection conn = openConnection(url, "GET");
			String body = getBodyFromConnection(conn);
			HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory);	
			return gson.fromJson(body, SwishPayment.class);
		} catch (Exception e) {
			HttpsURLConnection.setDefaultSSLSocketFactory(defaultSocketFactory);
			throw new SwishException("", e);
		}
	}
	
	private SSLContext getSSLContext() throws NoSuchAlgorithmException, KeyManagementException {
		SSLContext sslctx = SSLContext.getInstance("TLSv1.2");
		sslctx.init(keyStoreManagerFactory.getKeyManagers(), 
				trustStoreManagerFactory.getTrustManagers(), null);
		return sslctx;
	}
	
	private HttpsURLConnection openConnection(URL url, String method) throws IOException, KeyManagementException, NoSuchAlgorithmException {
		HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
		conn.setDoOutput(true);
		conn.setDoInput(true);
		conn.setInstanceFollowRedirects(true);			
		conn.setRequestMethod(method);
		conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
		conn.setUseCaches(false);
		return conn;
	}
	
	private void addBodyToConnection(HttpsURLConnection conn, String body) throws IOException {
		OutputStreamWriter wr= new OutputStreamWriter(conn.getOutputStream());
		wr.write(body);
		wr.flush();
		wr.close();
	}
	
	private String getBodyFromConnection(HttpsURLConnection conn) throws IOException {
		if(conn.getResponseCode() / 100 != 2)
			return null;
		InputStream stream = conn.getInputStream();
		InputStreamReader streamReader = new InputStreamReader(stream);
		BufferedReader reader = new BufferedReader(streamReader);
		StringBuilder response = new StringBuilder();
	    String currentLine;

	    while ((currentLine = reader.readLine()) != null) 
	        response.append(currentLine);

	    reader.close();
	    return response.toString();
	}

	private String getErrorBodyFromConnection(HttpsURLConnection conn) {
		InputStream stream = conn.getErrorStream();
		if(stream == null)
			return "";
		Scanner scanner = new Scanner(stream,"UTF-8");
		String errorString = scanner.useDelimiter("\\A").next();
		scanner.close();
		return errorString;
	}	
}
