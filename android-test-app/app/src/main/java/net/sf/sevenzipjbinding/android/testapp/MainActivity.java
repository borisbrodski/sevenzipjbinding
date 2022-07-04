package net.sf.sevenzipjbinding.android.testapp;

import android.os.Bundle;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.snackbar.Snackbar;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.navigation.fragment.NavHostFragment;

import android.view.View;

import android.view.Menu;
import android.view.MenuItem;

import net.sf.sevenzipjbinding.android.testapp.libtest.TestingCompress;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);


        FloatingActionButton fab = findViewById(R.id.run_tests);
        fab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                runTests(view);
            }
        });
    }

    private void runTests(View view) {
        NavHostFragment navFragment = (NavHostFragment) getSupportFragmentManager().findFragmentById(R.id.nav_host_fragment);
        OutputFragment outputFragment = navFragment != null ? (OutputFragment) navFragment.getChildFragmentManager().getFragments().get(0) : null;
        if (outputFragment == null) {
            Snackbar.make(view, "Couldn't get fragment", Snackbar.LENGTH_LONG).setAction("Action", null).show();
            return;
        }

        OutputStream os = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                outputFragment.putMsg("" + (char)b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                String string = new String(b, off, len);
                outputFragment.putMsg(string);
            }
        };
        try (PrintStream ps = new PrintStream(os)) {
            ps.println("------------------------------");
            ps.println("===> TestingCompress()");
            String filename = new File(this.getFilesDir() + "/","archive.zip").getAbsolutePath();
            new TestingCompress().compress(filename, ps);

            ps.println("===> TestingExtract()");
            new TestingCompress().compress(filename, ps);

            ps.println("===> Done");
            Snackbar.make(view, "7-Zip-JBinding tests finished", Snackbar.LENGTH_LONG).setAction("Action", null).show();
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        // Inflate the menu; this adds items to the action bar if it is present.
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        int id = item.getItemId();

        //noinspection SimplifiableIfStatement
        if (id == R.id.action_settings) {
            return true;
        }

        return super.onOptionsItemSelected(item);
    }
}