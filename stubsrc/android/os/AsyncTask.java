package android.os;

public class AsyncTask<Params, Progress, Result> {
    public void execute(Params... params) {}
    protected void onPreExecute() {}
    protected Result doInBackground(Params... params) { return null; }
    protected void onPostExecute(Result result) {}
}
